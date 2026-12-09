import os
import torch
from torch_geometric.data import Data
from dataset.data_util import build_vocabs_from_file, load_all_graphs_from_directory
from dataset.feature_engineering import feature_extractor
from gensim.models import fasttext

def create_preprocessed_dataset(
    data_dir_path : str,
    word2vec_path : str,
    source_path : str,
    sink_path: str,
    api_path : str,
    output_path : str,
    vector_dim : int = 32,
):
    try:
        gensim_model = fasttext.load_facebook_model(word2vec_path)
    except FileNotFoundError:
        print(f'no model: {word2vec_path}')
        return
    
    vocabs = build_vocabs_from_file(
        source_path, sink_path, api_path
    )
    raw_graph_list = load_all_graphs_from_directory(data_dir_path)

    processed_graph_list = []
    for graph in raw_graph_list:
        try:
            nodes_data = graph['nodes']
            links_data = graph['links']

            node_features = feature_extractor(
                nodes_data=nodes_data,
                gensim_model=gensim_model,
                vector_dim=vector_dim,
                vocabs=vocabs,
            )

            node_name_to_idx = {node['name']: i for i, node in enumerate(nodes_data)}
            source_nodes = [
                node_name_to_idx[link['source']] 
                for link in links_data 
                if link['source'] in node_name_to_idx and link['target'] in node_name_to_idx
            ]
            target_nodes = [
                node_name_to_idx[link['target']] 
                for link in links_data 
                if link['source'] in node_name_to_idx and link['target'] in node_name_to_idx
            ]

            edge_index = torch.tensor([source_nodes, target_nodes], dtype=torch.long)

            data_obj = Data(x=node_features, edge_index=edge_index)

            processed_graph_list.append(data_obj)
            #print('processed!!!!!')
        except Exception as e:
            print(f'error: {e}')
            continue

    torch.save(processed_graph_list, output_path)

if __name__ == '__main__':
    script_dir = os.path.dirname(os.path.abspath(__file__))
    data_base_path = os.path.join(script_dir, '..', 'data')

    data_dir_path = os.path.join(data_base_path, 'pcg')
    word2vec_path = os.path.join(data_base_path, 'cc.en.32.bin')
    source_path = os.path.join(data_base_path, 'source_to_category.json')
    sink_path = os.path.join(data_base_path, 'sink_to_category.json')
    api_path = os.path.join(data_base_path, 'api_to_category.json')
    output_path = os.path.join(data_base_path, 'preprocessed_graphs.pt')
    vector_dim = 32

    create_preprocessed_dataset(
        data_dir_path=data_dir_path,
        word2vec_path=word2vec_path,
        source_path=source_path,
        sink_path=sink_path,
        api_path=api_path,
        output_path=output_path,
        vector_dim=vector_dim
    )