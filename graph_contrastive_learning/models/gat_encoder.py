import torch
from torch import nn
import torch.nn.functional as F
from torch_geometric.nn import GATConv, global_add_pool

class GatEncoder(nn.Module):
    def __init__(self, input_dim, hidden_dim, num_layers, gat_heads=4, projection_dim=64):
        super(GatEncoder, self).__init__()
        self.layers = nn.ModuleList()
        self.batch_norms = nn.ModuleList()

        for i in range(num_layers):
            if i == 0:
                self.layers.append(GATConv(input_dim, hidden_dim, heads=gat_heads, dropout=0.2))
            else:
                self.layers.append(GATConv(hidden_dim * gat_heads, hidden_dim, heads=gat_heads, dropout=0.2))
            self.batch_norms.append(nn.BatchNorm1d(hidden_dim * gat_heads))

        project_input_dim = hidden_dim * gat_heads * num_layers
        self.project = nn.Sequential(
            nn.Linear(project_input_dim, project_input_dim),
            nn.ReLU(inplace=True),
            nn.Linear(project_input_dim, projection_dim)
        )

    def forward(self, x, edge_index, batch):
        z = x
        zs = []

        for conv, bn in zip(self.layers, self.batch_norms):
            z = conv(z, edge_index)
            z = F.elu(z)
            z = bn(z)
            zs.append(z)

        gs = [global_add_pool(node_rep, batch) for node_rep in zs]

        g = torch.cat(gs, dim=1)
        
        return g