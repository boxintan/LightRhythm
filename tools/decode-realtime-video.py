"""Decode an offline video to native-coordinate Y8 frames, preserving presentation times.

Requires PyAV and NumPy in the selected Python environment. Output contains private frames;
use a fresh directory under build/, never a tracked dataset. Does not alter the input video.
"""

import argparse
import hashlib
import json
from pathlib import Path

import av
import numpy as np


def decode(source: Path, output: Path, luma_only: bool = False,
           matrix_override: str | None = None, range_override: str | None = None) -> None:
    if not source.is_file():
        raise ValueError("Video input does not exist")
    # Refuse overwrites so baseline evidence remains intact.
    output.mkdir(parents=True, exist_ok=False)
    frames_directory = output / "frames"
    frames_directory.mkdir()
    digest = hashlib.sha256()
    with source.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    timestamps = []
    conversions = set()
    color_conversions = set()
    with av.open(str(source)) as container:
        if not container.streams.video:
            raise ValueError("Input has no video stream")
        stream = container.streams.video[0]
        metadata = {
            "source_sha256": digest.hexdigest(), "decoder": f"PyAV {av.__version__}",
            "codec": stream.codec_context.name,
            "declared_width": stream.width, "declared_height": stream.height,
            "average_frame_rate": str(stream.average_rate), "time_base": str(stream.time_base),
            "declared_duration_seconds": float(stream.duration * stream.time_base)
            if stream.duration is not None else None,
            "declared_frames": stream.frames,
            "coordinates": "native decoded plane; display rotation NOT applied",
        }
        with (output / "frames.tsv").open("w", encoding="utf-8", newline="") as manifest:
            manifest.write("index\ttimestampNs\twidth\theight\tfile" +
                           ("\n" if luma_only else "\tuFile\tvFile\tmatrix\trange\n"))
            for index, frame in enumerate(container.decode(stream)):
                if frame.pts is None or frame.time_base is None:
                    raise ValueError(f"Frame {index} has no presentation timestamp; refusing invented timing")
                # Keep real PTS, including unequal intervals. No frame-rate resampling.
                timestamp_ns = round(frame.pts * frame.time_base * 1_000_000_000)
                if timestamp_ns < 0:
                    raise ValueError("Negative presentation timestamp; explicitly rebase the input before replay")
                timestamps.append(timestamp_ns)
                decoded = frame
                if not luma_only and frame.format.name not in ("yuv420p", "yuvj420p"):
                    decoded = frame.reformat(format="yuv420p")
                    color_conversions.add(f"{frame.format.name} -> yuv420p via FFmpeg")
                components = decoded.format.components
                luma = components[0]
                native_y8 = (
                    luma.is_luma and luma.bits == 8 and
                    sum(component.plane == luma.plane for component in components) == 1
                )
                if native_y8:
                    plane = decoded.planes[luma.plane]
                    image = np.frombuffer(plane, dtype=np.uint8).reshape(plane.height, plane.line_size)
                    y8 = np.ascontiguousarray(image[:frame.height, :frame.width])
                    conversions.add(f"{decoded.format.name}: direct Y8 plane, encoded range retained")
                else:
                    y8 = np.ascontiguousarray(decoded.to_ndarray(format="gray"))
                    conversions.add(f"{decoded.format.name}: FFmpeg gray8 conversion; encoded range may change")
                if y8.shape != (frame.height, frame.width) or y8.dtype != np.uint8:
                    raise ValueError("Unexpected decoded plane shape/type")
                relative = f"frames/{index:06d}.y8"
                (output / relative).write_bytes(y8.tobytes())
                row = f"{index}\t{timestamp_ns}\t{frame.width}\t{frame.height}\t{relative}"
                if not luma_only:
                    matrix = matrix_override or {1: "BT709", 5: "BT601", 6: "BT601", 9: "BT2020"}.get(int(decoded.colorspace))
                    color_range = range_override or {1: "LIMITED", 2: "FULL"}.get(int(decoded.color_range))
                    if matrix is None or color_range is None:
                        raise ValueError("Unknown color matrix/range: explicitly pass --matrix/--range or --luma-only")
                    names = []
                    for plane_number, label in ((1, "u"), (2, "v")):
                        plane = decoded.planes[plane_number]
                        chroma = np.frombuffer(plane, dtype=np.uint8).reshape(plane.height, plane.line_size)
                        chroma = np.ascontiguousarray(chroma[:(frame.height + 1)//2, :(frame.width + 1)//2])
                        name = f"frames/{index:06d}.{label}8"
                        (output / name).write_bytes(chroma.tobytes())
                        names.append(name)
                    row += f"\t{names[0]}\t{names[1]}\t{matrix}\t{color_range}"
                    color_conversions.add(f"{matrix}/{color_range}: 8-bit YUV420")
                manifest.write(row + "\n")
                if index == 0:
                    metadata["display_rotation_degrees"] = getattr(frame, "rotation", None)
                    metadata["source_pixel_format"] = frame.format.name
                    metadata["color_range"] = str(frame.color_range)
                    metadata["colorspace"] = str(frame.colorspace)
        if not timestamps:
            raise ValueError("No frames decoded")
    metadata.update({
        "decoded_frames": len(timestamps), "first_timestamp_ns": timestamps[0],
        "last_timestamp_ns": timestamps[-1],
        "frame_intervals_ns": sorted(set(b - a for a, b in zip(timestamps, timestamps[1:]))),
        "luma_conversions": sorted(conversions),
        "color_conversions": sorted(color_conversions), "luma_only": luma_only,
        "no_resizing_or_rotation": True,
    })
    (output / "metadata.json").write_text(json.dumps(metadata, indent=2), encoding="utf-8")
    print(json.dumps(metadata, indent=2))
    print(f"Decoded input: {output / 'frames.tsv'}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--luma-only", action="store_true", help="Explicitly omit color planes")
    parser.add_argument("--matrix", choices=("BT601", "BT709", "BT2020"))
    parser.add_argument("--range", dest="color_range", choices=("FULL", "LIMITED"))
    arguments = parser.parse_args()
    decode(arguments.source, arguments.output, arguments.luma_only, arguments.matrix, arguments.color_range)
