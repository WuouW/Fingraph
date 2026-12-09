"""XGBoost baseline on the 71-dim graph features.

Protocol:
  * package-level (owner SDK) disjoint 7:1:2 split, no SDK leakage;
  * hyper-parameters tuned on the validation split;
  * val/test metrics: acc / pre / rec / f1 / fpr / fnr.

Usage:
    python xgboost_exp.py --dataset-dir <dir with 0.json and 1.json> \
                          --out-dir <model output dir> --search 60
"""
import os
import json
import numpy as np
import networkx as nx
import xgboost as xgb
from tqdm import tqdm

def extract_class_and_function_name(full_signature: str) -> tuple[str, str]:
    if not full_signature or full_signature == "null":
        return "", ""
    if ':' not in full_signature:
        return full_signature.strip(), ""

    class_part, method_part = full_signature.split(':', 1)
    class_name = class_part.strip()
    method_part = method_part.strip()

    if '(' in method_part:
        method_part = method_part.split('(', 1)[0]

    name_parts = method_part.split()
    if not name_parts:
        return class_name, ""
    function_name = name_parts[-1].strip()
    return class_name, function_name

def build_vocabs_from_file(source_json_path: str, sink_json_path: str, api_json_path: str) -> dict:
    vocabs = {
        'source_map': {}, 'sink_map': {}, 'api_map': {},
        'num_source_categories': 0, 'num_sink_categories': 0, 'num_api_categories': 0,
    }

    def load_mapping(filepath, map_key, num_key):
        try:
            with open(filepath, 'r', encoding='utf-8') as f:
                data = json.load(f)
                for full_sig, cat_id in data.items():
                    c_name, m_name = extract_class_and_function_name(full_sig)
                    if c_name and m_name:
                        vocabs[map_key][(c_name, m_name)] = cat_id
                if vocabs[map_key]:
                    vocabs[num_key] = max(vocabs[map_key].values()) + 1
        except Exception as e:
            print(f"Warning: Could not load {filepath} properly. Error: {e}")

    load_mapping(source_json_path, 'source_map', 'num_source_categories')
    load_mapping(sink_json_path, 'sink_map', 'num_sink_categories')
    load_mapping(api_json_path, 'api_map', 'num_api_categories')
    return vocabs

def extract_graph_features(graph_data: dict, vocabs: dict) -> np.ndarray:
    nodes = graph_data.get('nodes', [])
    links = graph_data.get('links', [])
    
    num_nodes_total = len(nodes)

    v_apis = np.zeros(max(1, vocabs['num_api_categories']))
    v_sources = np.zeros(max(1, vocabs['num_source_categories']))
    v_sinks = np.zeros(max(1, vocabs['num_sink_categories']))
    native_count = 0
    
    source_and_sink_nodes = set()
    
    G = nx.DiGraph()

    total_source_count = 0
    source_nodes = set()
    sink_nodes = set()

    for node in nodes:
        node_name = node.get('name', '')
        G.add_node(node_name)

        for sig, count in node.get('apis', {}).items():
            c_name, m_name = extract_class_and_function_name(sig)
            if (c_name, m_name) in vocabs['api_map']:
                v_apis[vocabs['api_map'][(c_name, m_name)]] += count

        is_source_or_sink = False

        sources = node.get('sources', [])
        total_source_count += len(sources)

        for sig in sources:
            c_name, m_name = extract_class_and_function_name(sig)
            if (c_name, m_name) in vocabs['source_map']:
                v_sources[vocabs['source_map'][(c_name, m_name)]] += 1
                is_source_or_sink = True
                source_nodes.add(node_name)

        raw_sinks = node.get('sink', [])
        if isinstance(raw_sinks, str):
            raw_sinks = [raw_sinks] if raw_sinks else []

        for sig in raw_sinks:
            c_name, m_name = extract_class_and_function_name(sig)
            if (c_name, m_name) in vocabs['sink_map']:
                v_sinks[vocabs['sink_map'][(c_name, m_name)]] += 1
                is_source_or_sink = True
                sink_nodes.add(node_name)

        if node.get('is_native', False):
            native_count += 1
            
        if is_source_or_sink:
            source_and_sink_nodes.add(node_name)

    native_ratio = native_count / num_nodes_total if num_nodes_total > 0 else 0.0

    for link in links:
        G.add_edge(link['source'], link['target'])

    num_nodes = G.number_of_nodes()
    num_edges = G.number_of_edges()
    density = nx.density(G) if num_nodes > 1 else 0.0
    
    if num_nodes > 0:
        in_degrees = [d for n, d in G.in_degree()]
        out_degrees = [d for n, d in G.out_degree()]
        
        in_deg_max = np.max(in_degrees)
        in_deg_avg = np.mean(in_degrees)
        out_deg_max = np.max(out_degrees)
        out_deg_avg = np.mean(out_degrees)
        
        entry_nodes = [n for n, d in G.in_degree() if d == 0]
        leaf_nodes = [n for n, d in G.out_degree() if d == 0]
        num_entry = len(entry_nodes)
        num_leaf = len(leaf_nodes)
    else:
        in_deg_max = in_deg_avg = out_deg_max = out_deg_avg = 0.0
        num_entry = num_leaf = 0
        entry_nodes = []

    high_indegree_nodes = sum(1 for _, d in G.in_degree() if d >= 2)
    high_indegree_ratio = high_indegree_nodes / num_nodes if num_nodes > 0 else 0.0

    avg_sink_source_depth = 0.0
    if entry_nodes and source_and_sink_nodes:
        depths = []
        for entry in entry_nodes:
            path_lengths = nx.single_source_shortest_path_length(G, entry)
            for target_node, length in path_lengths.items():
                if target_node in source_and_sink_nodes:
                    depths.append(length)
        if depths:
            avg_sink_source_depth = float(np.mean(depths))

    all_paths = []
    node_usage = set()

    if source_nodes and sink_nodes:
        for s in source_nodes:
            for t in sink_nodes:
                if s in G and t in G:
                    try:
                        path = nx.shortest_path(G, source=s, target=t)
                        all_paths.append(path)
                        node_usage.update(path)
                    except:
                        continue

    if all_paths:
        total_len = sum(len(p) for p in all_paths)
        unique_len = len(node_usage)
        path_overlap = unique_len / total_len if total_len > 0 else 0.0
    else:
        path_overlap = 0.0

    structural_features = np.array([
        num_nodes,
        num_edges,
        density,
        in_deg_max,
        in_deg_avg,
        out_deg_max,
        out_deg_avg,
        num_entry,
        num_leaf,
        avg_sink_source_depth,

        high_indegree_ratio,
        path_overlap
    ], dtype=np.float32)

    content_features = np.array([
        native_ratio,
        total_source_count
    ], dtype=np.float32)
    
    final_feature_vector = np.concatenate([
        v_apis,
        v_sources,
        v_sinks,
        content_features,
        structural_features
    ])
    
    return final_feature_vector

from collections import Counter, defaultdict
import argparse
import csv
import random

def node_package(node_name: str) -> str:
    """First two dot-separated segments of the class part."""
    cls = node_name.split(":", 1)[0].strip()
    parts = cls.split(".")
    return ".".join(parts[:2]) if len(parts) >= 2 else cls


def graph_package_counter(graph: dict):
    counter = Counter()
    for node in graph.get("nodes", []):
        pkg = node_package(node.get("name", ""))
        if pkg:
            counter[pkg] += 1
    return counter


def graph_owner_package(counter) -> str:
    if not counter:
        return "<EMPTY>"
    return sorted(counter.items(), key=lambda kv: (-kv[1], kv[0]))[0][0]


def load_and_extract_dataset(dataset_dir: str, vocabs: dict):
    """Return X, y and per-graph metadata (label, owner package, packages)."""
    X, y, graph_meta = [], [], []
    for label_str in ["0", "1"]:
        filepath = os.path.join(dataset_dir, f"{label_str}.json")
        if not os.path.exists(filepath):
            raise FileNotFoundError(filepath)
        print(f"Processing {filepath} ...")
        with open(filepath, "r", encoding="utf-8") as f:
            graphs = json.load(f)
        label = int(label_str)
        for i, graph in enumerate(tqdm(graphs, desc=f"Extracting features for class {label}")):
            X.append(extract_graph_features(graph, vocabs))
            y.append(label)
            packages = graph_package_counter(graph)
            graph_meta.append({
                "label": label,
                "file_index": i,
                "n_nodes": len(graph.get("nodes", [])),
                "owner": graph_owner_package(packages),
                "packages": dict(packages),
            })
    return np.array(X), np.array(y), graph_meta


# ---------------------------------------------------------------------------
# Package-level (SDK-leakage-free) 7:1:2 split
# ---------------------------------------------------------------------------
SPLIT_NAMES = ["train", "val", "test"]


def _loss(counts, n_total, n_pos, targets, lam):
    totals = counts.sum(axis=1)
    if np.any(totals <= 0):
        return 1e12
    prop = float(np.sum((totals / n_total - targets) ** 2))
    ratio = float(np.sum((counts[:, 1] / totals - n_pos / n_total) ** 2))
    return prop + lam * ratio


def _greedy_init(vals, targets, lam, rng):
    n_total = float(vals.sum())
    n_pos = float(vals[:, 1].sum())
    target_n = targets * n_total
    target_pos = targets * n_pos
    order = np.argsort(-(vals.sum(axis=1) + rng.random(len(vals)) * 1e-6))
    counts = np.zeros((3, 2), dtype=np.float64)
    assign = np.full(len(vals), -1, dtype=int)
    for i in order:
        v0, v1 = vals[i]
        scores = []
        for s in range(3):
            deficit_total = target_n[s] - (counts[s].sum() + v0 + v1)
            deficit_pos = target_pos[s] - (counts[s, 1] + v1)
            scores.append(deficit_total + lam * deficit_pos
                          - 3.0 * (max(0.0, -deficit_total) + lam * max(0.0, -deficit_pos)))
        s = int(np.argmax(scores))
        assign[i] = s
        counts[s, 0] += v0
        counts[s, 1] += v1
    return assign


def _hill_climb(vals, assign, targets, lam, iters, rng):
    n_total = float(vals.sum())
    n_pos = float(vals[:, 1].sum())
    n_pkg = len(vals)
    counts = np.zeros((3, 2), dtype=np.float64)
    for i, s in enumerate(assign):
        counts[s] += vals[i]
    current = _loss(counts, n_total, n_pos, targets, lam)
    best_assign, best_loss = assign.copy(), current
    for _ in range(iters):
        if rng.random() < 0.6:
            i = int(rng.integers(n_pkg))
            old = assign[i]
            new = int(rng.integers(2))
            new += int(new >= old)
            v = vals[i]
            counts[old] -= v
            counts[new] += v
            cand = _loss(counts, n_total, n_pos, targets, lam)
            if cand < current - 1e-15:
                assign[i] = new
                current = cand
                if current < best_loss:
                    best_loss, best_assign = current, assign.copy()
            else:
                counts[new] -= v
                counts[old] += v
        else:
            i = int(rng.integers(n_pkg))
            j = int(rng.integers(n_pkg))
            if assign[i] == assign[j]:
                continue
            si, sj = assign[i], assign[j]
            vi, vj = vals[i], vals[j]
            counts[si] -= vi
            counts[sj] -= vj
            counts[si] += vj
            counts[sj] += vi
            cand = _loss(counts, n_total, n_pos, targets, lam)
            if cand < current - 1e-15:
                assign[i], assign[j] = sj, si
                current = cand
                if current < best_loss:
                    best_loss, best_assign = current, assign.copy()
            else:
                counts[si] -= vj
                counts[sj] -= vi
                counts[si] += vi
                counts[sj] += vj
    return best_assign, best_loss


def optimise_package_assignment(pkg_stats, targets, lam=3.0, seed=42,
                                restarts=8, iters=30000):
    names = sorted(pkg_stats)
    vals = np.array([pkg_stats[p] for p in names], dtype=np.float64)
    rng = np.random.default_rng(seed)
    best_assign, best_loss = None, np.inf
    for _ in range(restarts):
        assign = _greedy_init(vals, targets, lam, rng)
        assign, loss = _hill_climb(vals, assign, targets, lam, iters, rng)
        if loss < best_loss:
            best_loss, best_assign = loss, assign
    return {p: SPLIT_NAMES[int(s)] for p, s in zip(names, best_assign)}, best_loss


def package_split(graph_meta, seed=42, targets=(0.7, 0.1, 0.2)):
    pkg_stats = defaultdict(lambda: [0, 0])
    for g in graph_meta:
        pkg_stats[g["owner"]][g["label"]] += 1
    pkg_stats = {k: tuple(v) for k, v in pkg_stats.items()}
    targets = np.asarray(targets, dtype=float)
    targets = targets / targets.sum()
    assignment, loss = optimise_package_assignment(pkg_stats, targets, seed=seed)
    indices = {s: [] for s in SPLIT_NAMES}
    for i, g in enumerate(graph_meta):
        indices[assignment[g["owner"]]].append(i)

    seen = {}
    for s in SPLIT_NAMES:
        for i in indices[s]:
            owner = graph_meta[i]["owner"]
            if owner in seen and seen[owner] != s:
                raise AssertionError(f"owner package leaked: {owner} in {seen[owner]} and {s}")
            seen[owner] = s

    pkg_nodes = {s: Counter() for s in SPLIT_NAMES}
    for s in SPLIT_NAMES:
        for i in indices[s]:
            for pkg, cnt in graph_meta[i]["packages"].items():
                pkg_nodes[s][pkg] += cnt
    diagnostics = {"splits": {}, "loss": float(loss), "targets": targets.tolist()}
    for s in SPLIT_NAMES:
        idx = indices[s]
        total_nodes = sum(pkg_nodes[s].values())
        cross = sum(cnt for pkg, cnt in pkg_nodes[s].items()
                    if assignment.get(pkg, s) != s)
        diagnostics["splits"][s] = {
            "n_graphs": len(idx),
            "n_neg": int(sum(1 for i in idx if graph_meta[i]["label"] == 0)),
            "n_pos": int(sum(1 for i in idx if graph_meta[i]["label"] == 1)),
            "owner_packages": int(sum(1 for p, v in assignment.items() if v == s)),
            "nodes_from_other_split_packages": int(cross),
            "cross_owned_package_node_ratio": round(cross / total_nodes, 4) if total_nodes else 0.0,
        }
    return indices, assignment, diagnostics


# ---------------------------------------------------------------------------
# Metrics / tuning
# ---------------------------------------------------------------------------
def compute_metrics(y_true, y_pred):
    tp = tn = fp = fn = 0
    for y, p in zip(y_true, y_pred):
        if y == 1 and p == 1:
            tp += 1
        elif y == 0 and p == 0:
            tn += 1
        elif y == 0 and p == 1:
            fp += 1
        else:
            fn += 1
    n = len(y_true)
    pre = tp / (tp + fp) if tp + fp else 0.0
    rec = tp / (tp + fn) if tp + fn else 0.0
    return {"n": n, "acc": (tp + tn) / n if n else 0.0, "pre": pre, "rec": rec,
            "f1": 2 * pre * rec / (pre + rec) if pre + rec else 0.0,
            "fpr": fp / (fp + tn) if fp + tn else 0.0,
            "fnr": fn / (fn + tp) if fn + tp else 0.0,
            "tp": tp, "tn": tn, "fp": fp, "fn": fn}


def make_configs(seed=42, search=40):
    default = dict(n_estimators=100, max_depth=6, learning_rate=0.1,
                   subsample=0.8, colsample_bytree=0.8,
                   random_state=seed, eval_metric="logloss",
                   tree_method="hist", n_jobs=4)
    rng = random.Random(seed)
    configs = [("default", default)]
    for i in range(search):
        configs.append((f"cfg{i:02d}", {
            "n_estimators": rng.choice([100, 200, 300, 400, 600]),
            "max_depth": rng.choice([3, 4, 5, 6, 8]),
            "learning_rate": rng.choice([0.03, 0.05, 0.1, 0.2]),
            "subsample": rng.choice([0.7, 0.8, 0.9, 1.0]),
            "colsample_bytree": rng.choice([0.6, 0.8, 1.0]),
            "min_child_weight": rng.choice([1, 3, 5]),
            "gamma": rng.choice([0.0, 0.1, 0.3]),
            "reg_lambda": rng.choice([1.0, 3.0, 5.0]),
            "random_state": seed, "eval_metric": "logloss",
            "tree_method": "hist", "n_jobs": 4,
        }))
    return configs


def tune(Xtr, ytr, Xva, yva, seed=42, search=40):
    rows = []
    best = None
    for name, cfg in make_configs(seed, search):
        model = xgb.XGBClassifier(**cfg)
        model.fit(Xtr, ytr)
        m = compute_metrics(yva, model.predict(Xva))
        rows.append({"config": name, **cfg,
                     "val_acc": m["acc"], "val_pre": m["pre"], "val_rec": m["rec"],
                     "val_f1": m["f1"], "val_fpr": m["fpr"], "val_fnr": m["fnr"]})
        if best is None or (m["f1"], m["acc"]) > (best[2]["f1"], best[2]["acc"]):
            best = (name, cfg, m, model)
    return best, rows


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--dataset-dir", default=None,
                        help="directory containing 0.json and 1.json (default: ./dataset)")
    parser.add_argument("--out-dir", default=None,
                        help="model/metrics output dir (default: ./model)")
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--search", type=int, default=40,
                        help="number of random XGBoost configs (0 = default only)")
    parser.add_argument("--train-ratio", type=float, default=0.7)
    parser.add_argument("--val-ratio", type=float, default=0.1)
    parser.add_argument("--test-ratio", type=float, default=0.2)
    args = parser.parse_args()
    ratios = np.array([args.train_ratio, args.val_ratio, args.test_ratio], dtype=float)
    if np.any(ratios < 0) or ratios.sum() <= 0:
        raise SystemExit("split ratios must be non-negative and sum to > 0")
    ratios = ratios / ratios.sum()

    script_dir = os.path.dirname(os.path.abspath(__file__))
    dataset_dir = args.dataset_dir or os.path.join(script_dir, "dataset")
    out_dir = args.out_dir or os.path.join(script_dir, "model")
    os.makedirs(out_dir, exist_ok=True)

    source_json = os.path.join(script_dir, "source_to_category.json")
    sink_json = os.path.join(script_dir, "sink_to_category.json")
    api_json = os.path.join(script_dir, "api_to_category.json")
    print("Loading vocabularies ...")
    vocabs = build_vocabs_from_file(source_json, sink_json, api_json)
    print("Vocab sizes - Sources: %d, Sinks: %d, APIs: %d"
          % (vocabs["num_source_categories"], vocabs["num_sink_categories"],
             vocabs["num_api_categories"]))

    X, y, graph_meta = load_and_extract_dataset(dataset_dir, vocabs)
    print("Total dataset: %d graphs, feature dim %d" % (len(y), X.shape[1]))

    indices, assignment, diagnostics = package_split(
        graph_meta, seed=args.seed, targets=ratios)
    for s in SPLIT_NAMES:
        d = diagnostics["splits"][s]
        print("%-5s graphs=%d neg=%d pos=%d owner_pkgs=%d cross_node_ratio=%.4f"
              % (s, d["n_graphs"], d["n_neg"], d["n_pos"], d["owner_packages"],
                 d["cross_owned_package_node_ratio"]))

    Xtr, ytr = X[indices["train"]], y[indices["train"]]
    Xva, yva = X[indices["val"]], y[indices["val"]]
    Xte, yte = X[indices["test"]], y[indices["test"]]

    print("Tuning on validation (%d configs) ..." % (args.search + 1))
    best, tuning_rows = tune(Xtr, ytr, Xva, yva, seed=args.seed, search=args.search)
    name, cfg, val_m, model = best
    test_m = compute_metrics(yte, model.predict(Xte))
    print("Best config: %s %s" % (name, cfg))
    for row_name, m in [("val", val_m), ("test", test_m)]:
        print("%-5s n=%d acc=%.4f pre=%.4f rec=%.4f f1=%.4f fpr=%.4f fnr=%.4f"
              % (row_name, m["n"], m["acc"], m["pre"], m["rec"], m["f1"], m["fpr"], m["fnr"]))

    model.save_model(os.path.join(out_dir, "xgb_baseline.json"))
    model.save_model(os.path.join(out_dir, "xgb_baseline.model"))

    fields = ["config", "n_estimators", "max_depth", "learning_rate", "subsample",
              "colsample_bytree", "min_child_weight", "gamma", "reg_lambda",
              "val_acc", "val_pre", "val_rec", "val_f1", "val_fpr", "val_fnr"]
    with open(os.path.join(out_dir, "tuning_results.csv"), "w", newline="",
              encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for r in tuning_rows:
            w.writerow({k: (round(r[k], 4) if isinstance(r.get(k), float) else r.get(k, ""))
                        for k in fields})

    metrics = [{"split": "val", **val_m}, {"split": "test", **test_m}]
    with open(os.path.join(out_dir, "metrics.csv"), "w", newline="",
              encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=["split", "n", "acc", "pre", "rec", "f1",
                                          "fpr", "fnr", "tp", "tn", "fp", "fn"])
        w.writeheader()
        for r in metrics:
            w.writerow({k: (round(r[k], 4) if isinstance(r[k], float) else r[k])
                        for k in w.fieldnames})
    with open(os.path.join(out_dir, "metrics.json"), "w", encoding="utf-8") as f:
        json.dump(metrics, f, ensure_ascii=False, indent=1)
    with open(os.path.join(out_dir, "best_params.json"), "w", encoding="utf-8") as f:
        json.dump({"config": name, "params": cfg, "val": val_m, "test": test_m},
                  f, ensure_ascii=False, indent=1)
    with open(os.path.join(out_dir, "split.json"), "w", encoding="utf-8") as f:
        json.dump({"targets": {s: float(v) for s, v in zip(SPLIT_NAMES, ratios)},
                   "seed": args.seed, "indices": indices,
                   "package_assignment": assignment,
                   "diagnostics": diagnostics}, f, ensure_ascii=False, indent=1)
    with open(os.path.join(out_dir, "split_diagnostics.json"), "w", encoding="utf-8") as f:
        json.dump(diagnostics, f, ensure_ascii=False, indent=1)
    with open(os.path.join(out_dir, "config.json"), "w", encoding="utf-8") as f:
        json.dump({"dataset_dir": dataset_dir, "n_graphs": int(len(y)),
                   "feature_dim": int(X.shape[1]), "best_config": name,
                   "best_params": cfg, "search_configs": args.search + 1,
                   "split_sizes": {s: len(indices[s]) for s in SPLIT_NAMES}},
                  f, ensure_ascii=False, indent=1)
    print("Saved model and metrics to %s" % out_dir)


if __name__ == "__main__":
    main()
