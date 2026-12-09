import re
from typing import Dict, List, Set, Tuple
import numpy as np
import torch
import gensim.downloader as api
from gensim.models import fasttext
from .data_util import (
    extract_class_and_function_name, 
    subtokenize
)

def feature_extractor(
    nodes_data: list, 
    gensim_model, 
    vector_dim: int,
    vocabs: dict
) -> torch.Tensor:
    all_node_features = []

    source_map = vocabs['source_map']
    sink_map = vocabs['sink_map']
    api_map = vocabs['api_map']
    num_source_categories = vocabs['num_source_categories']
    num_sink_categories = vocabs['num_sink_categories']
    num_api_categories = vocabs['num_api_categories']
    
    for node in nodes_data:
        name_vec = get_name_vector(node, gensim_model, vector_dim)
        sources_vec = get_sources_vector(node, num_source_categories, source_map)
        sinks_vec = get_sinks_vector(node, num_sink_categories, sink_map)
        apis_vec = get_apis_vector(node, num_api_categories, api_map)
        is_native_vec = get_is_native_vector(node)

        final_node_feature = torch.cat([
            name_vec,
            sources_vec,
            sinks_vec,
            apis_vec,
            is_native_vec
        ])
        all_node_features.append(final_node_feature)
        
    if not all_node_features:
        total_feature_dim = (vector_dim +
                             num_source_categories + 
                             num_sink_categories + 
                             num_api_categories
                             + 1)
        return torch.empty((0, total_feature_dim), dtype=torch.float32)
            
    return torch.stack(all_node_features)

def get_name_vector(
    node: Dict,
    gensim_model,
    vector_dim: int) -> torch.Tensor:
    full_signature = node.get('name', [])

    class_stopwords = {'com', 'android', 'util', 'utils', 'sdk', 'androidx', 'kotlin'}

    class_name, function_name = extract_class_and_function_name(full_signature)

    all_sub_tokens = []
    if class_name:
        class_parts = class_name.split('.')
        for part in class_parts:
            all_sub_tokens.extend(subtokenize(part, is_class_name=True, stopwords=class_stopwords))
    if function_name:
        all_sub_tokens.extend(subtokenize(function_name, is_class_name=False))

    word_vectors = []
    for token in all_sub_tokens:
        word_vectors.append(gensim_model.wv[token])
    if not word_vectors:
        return torch.zeros(vector_dim, dtype=torch.float32)
    else:
        vector_tensor = torch.tensor(np.array(word_vectors), dtype=torch.float32)
        final_vector = torch.mean(vector_tensor, dim=0)
        return final_vector
    
def get_sources_vector(
    node: Dict, 
    num_categories: int,
    source_map: Dict
) -> torch.Tensor:
    vector = torch.zeros(num_categories, dtype=torch.float32)
    source_signatures = node.get('sources', [])

    for signature in source_signatures:
        class_name, method_name = extract_class_and_function_name(signature)
        if not class_name or not method_name:
            continue
        source_key = (class_name, method_name)
        if source_key in source_map:
            category_id = source_map[source_key]
            vector[category_id] += 1.0
    return vector

def get_sinks_vector(
    node: Dict, 
    num_categories: int,
    sink_map: Dict
) -> torch.Tensor:
    vector = torch.zeros(num_categories, dtype=torch.float32)
    sink_signatures = node.get('sink', [])

    for signature in sink_signatures:
        class_name, method_name = extract_class_and_function_name(signature)
        if not class_name or not method_name:
            continue
        sink_key = (class_name, method_name)
        if sink_key in sink_map:
            category_id = sink_map[sink_key]
            vector[category_id] += 1.0
    return vector

def get_apis_vector(
    node: Dict, 
    num_categories: int,
    api_map: Dict
) -> torch.Tensor:
    vector = torch.zeros(num_categories, dtype=torch.float32)
    api_signatures = node.get('api', [])

    for signature in api_signatures:
        class_name, method_name = extract_class_and_function_name(signature)
        if not class_name or not method_name:
            continue
        api_key = (class_name, method_name)
        if api_key in api_map:
            category_id = api_map[api_key]
            vector[category_id] += 1.0
    return vector

def get_is_native_vector(node) -> torch.Tensor:
    is_native_status = node.get("is_native", False)
    feature_value = float(is_native_status)
    return torch.tensor([feature_value], dtype=torch.float32)
