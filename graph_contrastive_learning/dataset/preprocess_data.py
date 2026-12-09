from torch_geometric.loader import DataLoader
from gensim.models import fasttext
from .fp_dataset import FingerprintDataset
from .feature_engineering import feature_extractor
from .data_util import (
    build_vocabs_from_file, 
    load_all_graphs_from_directory, 
)

def data_preprocessing(preprocessed_file_path: str, config):
    fingerprint_dataset = FingerprintDataset(preprocessed_data_path=preprocessed_file_path)

    fingerprint_dataloader = DataLoader(
        fingerprint_dataset, 
        batch_size=config['pretrain']['batch_size'],
        shuffle=True,
        num_workers=8
    )
    return fingerprint_dataloader
    
