import os
import json
from gensim.models import fasttext
from sklearn.model_selection import train_test_split
import torch
from torch_geometric.data import Data
from torch_geometric.loader import DataLoader
from torch.utils.data import Subset
from tqdm import tqdm

from dataset.finetune_fp_dataset import SupervisedFingerprintDataset
from .feature_engineering import feature_extractor
from .data_util import (
    build_vocabs_from_file, 
    load_all_graphs_from_directory, 
)

def prepare_finetune_raw_data(data_dir_path: str):
    all_raw_graphs, all_labels = [], []
    path_0 = os.path.join(data_dir_path, '0.json')
    if os.path.exists(path_0):
        with open(path_0, 'r', encoding='utf-8') as f:
            graphs_label_0 = json.load(f)
            all_raw_graphs.extend(graphs_label_0)
            all_labels.extend([0] * len(graphs_label_0))
    path_1 = os.path.join(data_dir_path, '1.json')
    if os.path.exists(path_1):
        with open(path_1, 'r', encoding='utf-8') as f:
            graphs_label_1 = json.load(f)
            all_raw_graphs.extend(graphs_label_1)
            all_labels.extend([1] * len(graphs_label_1))
    print(f"Loaded {len(all_raw_graphs)} raw graphs and {len(all_labels)} labels in total.")
    return all_raw_graphs, all_labels

def create_finetune_dataloaders(
    data_dir_path: str,
    word2vec_path: str,
    source_json_path: str,
    sink_json_path: str,
    api_json_path: str,
    vector_dim: int = 32,
    batch_size: int = 32,
    train_ratio: float = 0.8,
    random_state: int = 42
):
    print("\n--- [Data Pipeline] Start ---")

    print("[Data Pipeline] Step 1: Loading common resources...")
    global_vocabs = build_vocabs_from_file(source_json_path, sink_json_path, api_json_path)
    gensim_model = fasttext.load_facebook_model(word2vec_path)

    print("[Data Pipeline] Step 2: Loading raw graph data and labels...")
    raw_graphs_list, labels_list = prepare_finetune_raw_data(data_dir_path)

    print("[Data Pipeline] Step 3: Instantiating SupervisedFingerprintDataset...")
    full_dataset = SupervisedFingerprintDataset(
        all_graphs_data=raw_graphs_list,
        labels=labels_list,
        feature_extractor=feature_extractor,
        vocab=global_vocabs,
        gensim_model=gensim_model,
        vector_dim=vector_dim
    )

    print("[Data Pipeline] Step 4: Splitting dataset...")
    indices = list(range(len(full_dataset)))
    train_indices, valid_indices, _, _ = train_test_split(
        indices,
        full_dataset.labels,
        test_size=(1.0 - train_ratio),
        stratify=full_dataset.labels,
        random_state=random_state
    )
    train_dataset = Subset(full_dataset, train_indices)
    valid_dataset = Subset(full_dataset, valid_indices)
    print(f"Split into {len(train_dataset)} training and {len(valid_dataset)} validation samples.")

    print("[Data Pipeline] Step 5: Creating DataLoaders...")
    train_loader = DataLoader(train_dataset, batch_size=batch_size, shuffle=True)
    valid_loader = DataLoader(valid_dataset, batch_size=batch_size, shuffle=False)
    
    print("--- [Data Pipeline] End ---")
    return train_loader, valid_loader
