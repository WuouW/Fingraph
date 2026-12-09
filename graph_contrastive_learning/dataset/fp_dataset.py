import torch
from torch_geometric.data import Data, Dataset

class FingerprintDataset(Dataset):
    def __init__(self, preprocessed_data_path: str):
        super().__init__
        self.data_list = torch.load(preprocessed_data_path)

    def __len__(self):
        return len(self.data_list)
    
    def __getitem__(self, idx: int) -> Data:
        return self.data_list[idx]