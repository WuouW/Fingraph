import torch
import networkx as nx
from GCL.augmentors.augmentor import Augmentor, Graph
from torch_geometric.utils import to_networkx, from_networkx
from torch_geometric.data import Data

class PathPreservingNodeDropping(Augmentor):
    def __init__(self, pn: float):
        super(PathPreservingNodeDropping, self).__init__()
        self.pn = pn

    def augment(self, g: Graph) -> Graph:
        x, edge_index, _ = g.unfold()

        original_device = x.device

        source_features = x[:, 300:598]
        sink_features = x[:, 598:616]
        is_important_mask = (source_features.sum(dim=1) > 0) | (sink_features.sum(dim=1) > 0)
        all_node_indices = torch.arange(x.size(0), device=original_device)
        initial_candidate_nodes_indices = all_node_indices[~is_important_mask].cpu().tolist()

        pyg_data = Data(x=x, edge_index=edge_index)
        temp_g_nx = to_networkx(pyg_data, to_undirected=False)
        
        final_candidate_nodes_indices = []
        for node_idx in initial_candidate_nodes_indices:
            in_degree = len(list(temp_g_nx.predecessors(node_idx)))
            out_degree = len(list(temp_g_nx.successors(node_idx)))
            if in_degree > 0 and out_degree > 0:
                final_candidate_nodes_indices.append(node_idx)

        num_to_drop = int(len(final_candidate_nodes_indices) * self.pn)
        if num_to_drop == 0:
            return g

        perm = torch.randperm(len(final_candidate_nodes_indices))
        nodes_to_drop_indices_in_list = perm[:num_to_drop].tolist()
        nodes_to_drop = [final_candidate_nodes_indices[i] for i in nodes_to_drop_indices_in_list]

        for node_idx in nodes_to_drop:
            if not temp_g_nx.has_node(node_idx): continue

            predecessors = list(temp_g_nx.predecessors(node_idx))
            successors = list(temp_g_nx.successors(node_idx))

            for u in predecessors:
                for v in successors:
                    if not temp_g_nx.has_edge(u, v):
                        temp_g_nx.add_edge(u, v)
            
            temp_g_nx.remove_node(node_idx)

        new_edge_index = from_networkx(temp_g_nx).edge_index

        new_edge_index = new_edge_index.to(original_device)
        
        return Graph(x=x, edge_index=new_edge_index, edge_weights=None)
