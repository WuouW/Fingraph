import torch
from torch_geometric.data import Data, Dataset

class MyFingerprintDataset(Dataset):
    def __init__(self, 
                 all_graphs_data: list, 
                 feature_extractor, 
                 vocab: dict, 
                 gensim_model,
                 vector_dim: int):
        super(MyFingerprintDataset, self).__init__()
        self.all_graphs_data = all_graphs_data
        self.feature_extractor = feature_extractor
        self.vocab = vocab
        self.gensim_model = gensim_model
        self.vector_dim = vector_dim

    def __len__(self):
        return len(self.all_graphs_data)

    def __getitem__(self, idx: int) -> Data:
        graph_data = self.all_graphs_data[idx]

        nodes_data = graph_data['nodes']
        node_name_to_idx = {node['name']: i for i, node in enumerate(nodes_data)}
        
        edge_sources = []
        edge_targets = []
        for link in graph_data['links']:
            src_name, tgt_name = link['source'], link['target']
            if src_name in node_name_to_idx and tgt_name in node_name_to_idx:
                edge_sources.append(node_name_to_idx[src_name])
                edge_targets.append(node_name_to_idx[tgt_name])
        
        edge_index = torch.tensor([edge_sources, edge_targets], dtype=torch.long)

        node_features_x = self.feature_extractor(
            nodes_data,
            self.gensim_model,
            self.vector_dim,
            self.vocab
        )

        return Data(x=node_features_x, edge_index=edge_index)

class SupervisedFingerprintDataset(MyFingerprintDataset):
    def __init__(self, 
                 all_graphs_data: list, 
                 labels: list,
                 feature_extractor, 
                 vocab: dict, 
                 gensim_model,
                 vector_dim: int):

        super().__init__(
            all_graphs_data=all_graphs_data,
            feature_extractor=feature_extractor,
            vocab=vocab,
            gensim_model=gensim_model,
            vector_dim=vector_dim
        )

        self.labels = labels

        if len(self.all_graphs_data) != len(self.labels):
            raise ValueError("The number of graphs and labels must be the same.")

    def __getitem__(self, idx: int) -> Data:
        data = super().__getitem__(idx)
        label = self.labels[idx]
        data.y = torch.tensor([label], dtype=torch.long)
        return data