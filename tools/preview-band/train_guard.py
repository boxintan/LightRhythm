"""Learn how much of the frozen preview correction to keep. NumPy only."""
import argparse
from pathlib import Path
import numpy as np
from train import export

START, SPLIT, END = 100000, 120000, 124000
INPUTS, HIDDEN = 14, 10


def forward(x, params):
    w1, b1, w2, b2 = params
    hidden = np.tanh(x @ w1 + b1)
    return hidden, 1 / (1 + np.exp(-(hidden @ w2 + b2)))


def keep(probability):
    # End zones guarantee exact pass-through at both ends of the range.
    return np.clip((probability - .06) / .86, 0, 1)


def fit(x, target, weights, training, validation):
    rng = np.random.default_rng(1217)
    params = [rng.normal(0, .25, (INPUTS, HIDDEN)), np.zeros(HIDDEN),
              rng.normal(0, .25, HIDDEN), np.zeros(1)]
    m, v = [[np.zeros_like(p) for p in params] for _ in range(2)]
    best, step = np.inf, 0
    for epoch in range(80):
        order = rng.permutation(np.flatnonzero(training))
        for start in range(0, len(order), 128):
            ids = order[start:start+128]
            a, out = forward(x[ids], params)
            # Weighted cross entropy with soft targets. A fraction of zero means
            # skipping the whole correction is preferable to applying it.
            d = (out - target[ids]) * weights[ids] / len(ids)
            da = (d[:, None] * params[2]) * (1 - a*a)
            grads = (x[ids].T @ da, da.sum(0), a.T @ d, d.sum(keepdims=True))
            step += 1
            for j, grad in enumerate(grads):
                m[j] = .9 * m[j] + .1 * grad
                v[j] = .999 * v[j] + .001 * grad**2
                params[j] -= .004 * (m[j]/(1-.9**step)) / (np.sqrt(v[j]/(1-.999**step)) + 1e-8)
        pred = keep(forward(x[validation], params)[1])
        loss = np.mean(weights[validation] * (pred - target[validation])**2)
        if loss < best:
            best, chosen, result = loss, epoch + 1, [p.copy() for p in params]
    print("Chosen epoch", chosen, "weighted validation MSE", round(best, 6))
    return result


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("dataset", type=Path)
    parser.add_argument("weights", type=Path)
    args = parser.parse_args()
    rows = [line.split() for line in args.dataset.read_text().splitlines()]
    ids = np.array([int(r[0]) for r in rows])
    assert len(set(ids)) == len(ids) and ids.min() >= START and ids.max() < END
    present = np.array([r[2] == "true" for r in rows])
    data = np.array([r[3:] for r in rows], float)
    assert data.shape == (len(ids), 3 + INPUTS) and np.isfinite(data).all()
    base, cross, power = data[:, :3].T
    raw = data[:, 3:]
    training, validation = ids < SPLIT, ids >= SPLIT
    assert training.any() and validation.any()
    mean, std = raw[training].mean(0), raw[training].std(0).clip(.0001)
    x = np.clip((raw - mean) / std, -5, 5)
    # E(k) = base + 2 * cross * k + power * k^2, scaled by the first model.
    target = np.clip(-cross / np.maximum(power, 1e-7), 0, 1)
    weights = np.clip(np.sqrt(power) / 12, .25, 2)
    print("Active training/validation frames", training.sum(), validation.sum())
    params = fit(x, target, weights, training, validation)
    export(args.weights, mean, std, params, name="SlideGuardWeights", script="train_guard.py")
    k = keep(forward(x, params)[1])
    for name, group in [("banded", present), ("clean", ~present)]:
        mask = validation & group
        for label, gain in [("before", 1), ("after", k)]:
            err = base + 2 * cross * gain + power * gain**2
            print(name, label, "active", mask.sum(), "RMS", round(np.sqrt(err[mask].mean()), 4),
                  "worse than input", (err[mask] > base[mask]).sum())
    print("Parity input", raw[0].tolist(), "multiplier", k[0])


if __name__ == "__main__":
    main()
