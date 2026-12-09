import torch
import random
import networkx as nx
from GCL.augmentors.augmentor import Augmentor, Graph
from torch_geometric.utils import to_networkx, from_networkx, sort_edge_index
from torch_geometric.data import Data

class IntraGraphEdgeAdding(Augmentor):
    def __init__(self, pe: float):
        super(IntraGraphEdgeAdding, self).__init__()
        self.pe = pe

    def augment(self, g: Graph) -> Graph:
        x, edge_index, _ = g.unfold()

        original_device = x.device

        pyg_data = Data(edge_index=edge_index, num_nodes=x.size(0))
        temp_g_nx = to_networkx(pyg_data, to_undirected=False)

        subgraphs_nodes = list(nx.weakly_connected_components(temp_g_nx))

        new_edges_to_add = []

        for node_set in subgraphs_nodes:
            node_list = list(node_set)
            if len(node_list) <= 1:
                continue
            subgraph = temp_g_nx.subgraph(node_list)
            num_original_edges = subgraph.number_of_edges()
            num_to_add = round(num_original_edges * self.pe)

            if num_to_add == 0:
                continue

            for _ in range(num_to_add):
                source_node = random.choice(node_list)
                target_node = random.choice(node_list)

                if source_node != target_node and not temp_g_nx.has_edge(source_node, target_node):
                    new_edges_to_add.append((source_node, target_node))

        if new_edges_to_add:
            temp_g_nx.add_edges_from(new_edges_to_add)
            new_edge_index = from_networkx(temp_g_nx).edge_index
            new_edge_index = sort_edge_index(new_edge_index)

            new_edge_index = new_edge_index.to(original_device)
            
            return Graph(x=x, edge_index=new_edge_index, edge_weights=None)
        else:
            return g