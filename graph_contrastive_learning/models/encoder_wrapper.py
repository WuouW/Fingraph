import torch

class EncoderWrapper(torch.nn.Module):
    def __init__(self, encoder, augmentor):
        super(EncoderWrapper, self).__init__()
        self.encoder = encoder
        self.augmentor = augmentor

    def forward(self, data):
        x, edge_index, batch = data.x, data.edge_index, data.batch

        aug1, aug2 = self.augmentor
        x1, edge_index1, _ = aug1(x, edge_index)
        x2, edge_index2, _ = aug2(x, edge_index)

        z1 = self.encoder(x1, edge_index1, batch)
        z2 = self.encoder(x2, edge_index2, batch)
        
        return z1, z2