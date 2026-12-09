import json
import os
import yaml
import torch
from torch import nn
from tqdm import tqdm
from torch.optim import Adam
from torch_geometric.data import DataLoader
from sklearn.model_selection import train_test_split
from sklearn.metrics import classification_report
import copy
from torch.utils.data import Subset
import os
import csv
from sklearn.metrics import accuracy_score, precision_score, recall_score, f1_score

from dataset.data_util import build_vocabs_from_file
from dataset.feature_engineering import feature_extractor
from dataset.finetune_fp_dataset import SupervisedFingerprintDataset
from dataset.process_data_finetune import create_finetune_dataloaders
from models.gat_encoder import GatEncoder

class GraphClassifier(nn.Module):

    def __init__(self, encoder, hidden_dim, num_classes):
        super(GraphClassifier, self).__init__()
        self.encoder = encoder
        self.classifier = nn.Linear(hidden_dim, num_classes)

    def forward(self, data):
        graph_embedding = self.encoder(data.x, data.edge_index, data.batch)
        return self.classifier(graph_embedding)

def main():
    script_dir = os.path.dirname(os.path.abspath(__file__))
    data_base_path = os.path.join(script_dir, '..', 'data')
    config_path = os.path.join(script_dir, 'configs', 'gat_graphcl_config.yaml')
    with open(config_path, 'r', encoding='utf-8') as f:
        config = yaml.safe_load(f)
    
    device = torch.device('cuda' if torch.cuda.is_available() else 'cpu')

    train_loader, valid_loader = create_finetune_dataloaders(
        data_dir_path=os.path.join(script_dir, config['data']['finetune_data_dir']),
        word2vec_path=os.path.join(data_base_path, 'cc.en.32.bin'),
        source_json_path=os.path.join(data_base_path, 'source_to_category.json'),
        sink_json_path=os.path.join(data_base_path, 'sink_to_category.json'),
        api_json_path=os.path.join(data_base_path, 'api_to_category.json'),
    )

    encoder = GatEncoder(
        input_dim=config['model']['input_dim'],
        hidden_dim=config['model']['hidden_dim'],
        num_layers=config['model']['num_layers'],
        gat_heads=config['model']['gat_heads'],
        projection_dim=config['model']['projection_dim']
    ).to(device)
    
    config['pretrain']['output_path'] = os.path.join(script_dir, '../model', 'gat_encoder_pretrained.pth')
    encoder.load_state_dict(torch.load(config['pretrain']['output_path'], map_location=device))

    for param in encoder.parameters():
        param.requires_grad = False

    classifier = GraphClassifier(
        encoder=encoder,
        hidden_dim=config['model']['hidden_dim'] * config['model']['gat_heads'] * 2,
        num_classes=config['finetune']['num_classes']
    ).to(device)

    optimizer = Adam(classifier.classifier.parameters(), lr=config['finetune']['learning_rate'])
    criterion = nn.CrossEntropyLoss()

    patience = config['finetune']['early_stopping_patience']
    patience_counter = 0
    best_val_loss = float('inf')
    best_model_state = None

    log_dir = os.path.join(script_dir, "../res")
    os.makedirs(log_dir, exist_ok=True)
    log_file_path = os.path.join(log_dir, "finetune_metrics.txt")

    with open(log_file_path, 'w', encoding='utf-8') as f:
        header = f"{'Epoch':<10}{'Train Loss':<15}{'Val Loss':<15}{'Accuracy':<15}{'Precision':<15}{'Recall':<15}{'F1 Score':<15}\n"
        f.write(header)
        f.write("=" * (len(header) -1) + "\n")

    for epoch in range(1, config['finetune']['epochs'] + 1):
        classifier.train()
        total_train_loss = 0
        for data in tqdm(train_loader, desc=f"Epoch {epoch}/{config['finetune']['epochs']} [Training]"):
            data = data.to(device)
            optimizer.zero_grad()
            output = classifier(data)
            loss = criterion(output, data.y)
            loss.backward()
            optimizer.step()
            total_train_loss += loss.item()
        avg_train_loss = total_train_loss / len(train_loader)

        classifier.eval()
        total_val_loss = 0
        all_val_preds = []
        all_val_labels = []
        with torch.no_grad():
            for data in valid_loader:
                data = data.to(device)
                output = classifier(data)
                loss = criterion(output, data.y)
                total_val_loss += loss.item()
                preds = output.argmax(dim=1)
                all_val_preds.extend(preds.cpu().numpy())
                all_val_labels.extend(data.y.cpu().numpy())
        
        avg_val_loss = total_val_loss / len(valid_loader)

        accuracy = accuracy_score(all_val_labels, all_val_preds)
        precision = precision_score(all_val_labels, all_val_preds, zero_division=0)
        recall = recall_score(all_val_labels, all_val_preds, zero_division=0)
        f1 = f1_score(all_val_labels, all_val_preds, zero_division=0)

        print(
            f"Epoch {epoch:03d} | Train Loss: {avg_train_loss:.4f} | Val Loss: {avg_val_loss:.4f} | "
            f"Accuracy: {accuracy:.4f} | Precision: {precision:.4f} | "
            f"Recall: {recall:.4f} | F1: {f1:.4f}"
        )

        with open(log_file_path, 'a', encoding='utf-8') as f:
            log_line = (
                f"{epoch:<10}"
                f"{avg_train_loss:<15.4f}"
                f"{avg_val_loss:<15.4f}"
                f"{accuracy:<15.4f}"
                f"{precision:<15.4f}"
                f"{recall:<15.4f}"
                f"{f1:<15.4f}\n"
            )
            f.write(log_line)

        if avg_val_loss < best_val_loss:
            best_val_loss = avg_val_loss
            patience_counter = 0
            best_model_state = copy.deepcopy(classifier.classifier.state_dict())
        else:
            patience_counter += 1
        
        if patience_counter >= patience:
            break

    if best_model_state:
        classifier.classifier.load_state_dict(best_model_state)
        finetune_model_path = os.path.join(script_dir, config['finetune']['finetune_output_path'])
        torch.save(best_model_state, finetune_model_path)

    classifier.eval()
    all_preds = []
    all_labels = []
    with torch.no_grad():
        for data in valid_loader:
            data = data.to(device)
            output = classifier(data)
            preds = output.argmax(dim=1)
            all_preds.extend(preds.cpu().numpy())
            all_labels.extend(data.y.cpu().numpy())


if __name__ == '__main__':
    main()