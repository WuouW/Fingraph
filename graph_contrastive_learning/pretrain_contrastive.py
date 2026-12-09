import os
import yaml
import torch
import GCL.losses as L
import GCL.augmentors as A
from tqdm import tqdm
from torch.optim import Adam
from torch_geometric.data import DataLoader
from GCL.models import DualBranchContrast

from custom_augmentors.edge_adding_augmentor import IntraGraphEdgeAdding
from custom_augmentors.path_preserving_augmentor import PathPreservingNodeDropping
from custom_augmentors.source_feature_augmentor import SourceFeatureAugmentation
from dataset.preprocess_data import data_preprocessing
from models.encoder_wrapper import EncoderWrapper
from models.gat_encoder import GatEncoder

def main():
    script_dir = os.path.dirname(os.path.abspath(__file__))

    config_path = os.path.join(script_dir, 'configs', 'gat_graphcl_config.yaml')
    with open(config_path, 'r', encoding='utf-8') as f:
        config = yaml.safe_load(f)
    
    device = torch.device('cuda' if torch.cuda.is_available() else 'cpu')

    print("Loading preprocessed data...")
    data_base_path = os.path.join(script_dir, '..', 'data')
    preprocessed_file_path = os.path.join(data_base_path, 'preprocessed_graphs.pt')
    dataloader = data_preprocessing(preprocessed_file_path=preprocessed_file_path, config=config)
    print("Data loaded.")

    aug1 = A.Identity()
    aug2 = A.RandomChoice([PathPreservingNodeDropping(pn=0.1),
                           SourceFeatureAugmentation(add_prob=0.1, remove_prob=0.1),
                           IntraGraphEdgeAdding(pe=0.1),
                           A.FeatureDropout(pf=0.1)], 2)

    gconv = GatEncoder(
        input_dim=config['model']['input_dim'],
        hidden_dim=config['model']['hidden_dim'],
        num_layers=config['model']['num_layers'],
        gat_heads=config['model']['gat_heads'],
        projection_dim=config['model']['projection_dim']
    ).to(device)

    encoder_model = EncoderWrapper(encoder=gconv, augmentor=(aug1, aug2)).to(device)
    
    contrast_model = DualBranchContrast(
        loss=L.InfoNCE(tau=config['pretrain']['temperature']), 
        mode='G2G'
    ).to(device)

    optimizer = Adam(encoder_model.parameters(), lr=config['pretrain']['learning_rate'], weight_decay=config['pretrain']['weight_decay'])

    start_epoch = 1
    checkpoint_path = os.path.join(script_dir, config['pretrain']['checkpoint_path'])
    if os.path.exists(checkpoint_path):
        checkpoint = torch.load(checkpoint_path, map_location=device)
        encoder_model.load_state_dict(checkpoint['model_state_dict'])
        optimizer.load_state_dict(checkpoint['optimizer_state_dict'])
        start_epoch = checkpoint['epoch'] + 1
        last_loss = checkpoint['loss']

    print("Starting pre-training...")
    with tqdm(total=config['pretrain']['epochs'], desc='(Pre-training)') as pbar:
        for epoch in range(start_epoch, config['pretrain']['epochs'] + 1):
            encoder_model.train()
            epoch_loss = 0

            pbar.write(f"--- Epoch {epoch}/{config['pretrain']['epochs']} ---")

            for data in dataloader:
                data = data.to(device)
                optimizer.zero_grad()
                z1, z2 = encoder_model(data)
                p1 = encoder_model.encoder.project(z1)
                p2 = encoder_model.encoder.project(z2)
                loss = contrast_model(g1=p1, g2=p2)
                loss.backward()
                optimizer.step()
                epoch_loss += loss.item()

                pbar.write(f"  Batch Loss: {loss.item():.4f}")
            
            avg_loss = epoch_loss / len(dataloader)
            pbar.set_postfix({'loss': avg_loss})
            pbar.update()

            loss_file = "D:/experiments/FPGCL/loss.txt"
            with open(loss_file, 'a') as f:
                f.write(f"Epoch {epoch},{avg_loss:.4f}\n")

            checkpoint_data = {
                'epoch' : epoch,
                'model_state_dict' : encoder_model.state_dict(),
                'optimizer_state_dict' : optimizer.state_dict(),
                'loss' : avg_loss,
            }
            torch.save(checkpoint_data, checkpoint_path)

    print("Pre-training finished. Saving model...")
    pretrained_model_path = os.path.join(script_dir, '../model', 'gat_encoder_pretrained.pth')
    torch.save(gconv.state_dict(), pretrained_model_path)
    print(f"Model saved to {config['pretrain']['output_path']}")

if __name__ == '__main__':
    main()