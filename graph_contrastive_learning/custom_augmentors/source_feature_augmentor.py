import random
import torch
import networkx as nx
from GCL.augmentors.augmentor import Augmentor, Graph
from torch_geometric.utils import to_networkx, from_networkx

class SourceFeatureAugmentation(Augmentor):
    def __init__(self, add_prob=0.1, remove_prob=0.1):
        super(SourceFeatureAugmentation, self).__init__()
        self.add_prob = add_prob
        self.remove_prob = remove_prob
        self.new_node_ratio = 0.3

    def augment(self, g: Graph) -> Graph:
        x, edge_index, edge_weights = g.unfold()
        new_x = x.clone()
        num_nodes = x.size(0)
        source_slice = slice(32, 76)
        sink_slice = slice(76, 80)
        source_nodes_indices = []
        potential_new_nodes_indices = []
        for i in range(num_nodes):
            is_source = new_x[i, source_slice].sum() > 0
            is_sink = new_x[i, sink_slice].sum() > 0
            if is_source:
                source_nodes_indices.append(i)
            elif not is_sink:
                potential_new_nodes_indices.append(i)

        num_to_add_total = round(num_nodes * self.add_prob)
        if num_to_add_total > 0:
            num_for_new_nodes = round(num_to_add_total * self.new_node_ratio)
            num_for_existing_nodes = num_to_add_total - num_for_new_nodes

            nodes_to_become_source = random.sample(
                potential_new_nodes_indices, 
                min(num_for_new_nodes, len(potential_new_nodes_indices))
            )
            for node_idx in nodes_to_become_source:
                idx_to_add = torch.randint(source_slice.start, source_slice.stop, (1,)).item()
                new_x[node_idx, idx_to_add] += random.randint(1, 3)

            nodes_to_add_more_sources = random.sample(
                source_nodes_indices,
                min(num_for_existing_nodes, len(source_nodes_indices))
            )
            for node_idx in nodes_to_add_more_sources:
                inactive_source_indices = torch.where(new_x[node_idx, source_slice] == 0)[0]
                if len(inactive_source_indices) > 0:
                    num_to_add = min(3, len(inactive_source_indices))
                    perm = torch.randperm(len(inactive_source_indices))
                    local_indices_to_add = inactive_source_indices[perm[:num_to_add]]
                    global_indices_to_add = source_slice.start + local_indices_to_add
                    for idx in global_indices_to_add:
                        new_x[node_idx, idx] += random.randint(1, 3)

        num_sinks_to_add = min(2, num_nodes)
        if num_sinks_to_add > 0:
            nodes_to_add_sink = random.sample(range(num_nodes), num_sinks_to_add)
            for node_idx in nodes_to_add_sink:
                sink_idx_to_add = torch.randint(sink_slice.start, sink_slice.stop, (1,)).item()
                new_x[node_idx, sink_idx_to_add] += random.randint(1, 2)

        all_active_sources_pool = []
        for node_idx in range(num_nodes):
            active_indices_local = torch.where(new_x[node_idx, source_slice] > 0)[0]
            for local_idx in active_indices_local:
                global_idx = source_slice.start + local_idx.item()
                all_active_sources_pool.append((node_idx, global_idx))
        if all_active_sources_pool:
            num_to_remove = min(3, len(all_active_sources_pool))
            attributes_to_remove = random.sample(all_active_sources_pool, num_to_remove)
            for node_idx, global_attr_idx in attributes_to_remove:
                current_value = new_x[node_idx, global_attr_idx].item()
                amount_to_remove = random.randint(1, 2)
                new_x[node_idx, global_attr_idx] = max(0.0, current_value - amount_to_remove)

        return Graph(x=new_x, edge_index=edge_index, edge_weights=edge_weights)