import os
import json
import re
from typing import Dict, List, Set, Tuple
from tqdm import tqdm

def load_all_graphs_from_directory(directory_path: str) -> list:
    all_graphs_data = []

    json_files = sorted([f for f in os.listdir(directory_path) if f.endswith('.json')])
    
    for filename in tqdm(json_files, desc="reading file..."):
        filepath = os.path.join(directory_path, filename)
        with open(filepath, 'r', encoding='utf-8') as f:
            try:
                graphs_in_file = json.load(f)
                all_graphs_data.extend(graphs_in_file)
            except Exception as e:
                print(f"err：{filepath}")

    return all_graphs_data

def build_vocabs_from_file(
    source_json_path: str,
    sink_json_path: str,
    api_json_path: str,
) -> Dict:
    vocabs = {
        'source_map': {},
        'sink_map': {},
        'api_map': {},
        'num_source_categories': 0,
        'num_sink_categories': 0,
        'num_api_categories': 0,
    }

    try:
        with open(source_json_path, 'r', encoding='utf-8') as f:
            source_data = json.load(f)
            for full_sig, cat_id in source_data.items():
                class_name, method_name = extract_class_and_function_name(full_sig)
                if class_name and method_name:
                    vocabs['source_map'][(class_name, method_name)] = cat_id
            if vocabs['source_map']:
                vocabs['num_source_categories'] = max(vocabs['source_map'].values()) + 1

        with open(sink_json_path, 'r', encoding='utf-8') as f:
            sink_data = json.load(f)
            for full_sig, cat_id in sink_data.items():
                class_name, method_name = extract_class_and_function_name(full_sig)
                if class_name and method_name:
                    vocabs['sink_map'][(class_name, method_name)] = cat_id
            if vocabs['sink_map']:
                vocabs['num_sink_categories'] = max(vocabs['sink_map'].values()) + 1

        with open(api_json_path, 'r', encoding='utf-8') as f:
            api_data = json.load(f)
            for full_sig, cat_id in api_data.items():
                class_name, method_name = extract_class_and_function_name(full_sig)
                if class_name and method_name:
                    vocabs['api_map'][(class_name, method_name)] = cat_id
            if vocabs['api_map']:
                vocabs['num_api_categories'] = max(vocabs['api_map'].values()) + 1
    except FileNotFoundError as e:
        print(f"err: no file {e.filename}")
        return vocabs
    except json.JSONDecodeError:
        print("json error. ")
        return vocabs
    return vocabs

def extract_class_and_function_name(full_signature: str) -> tuple[str, str]:
    if ':' not in full_signature:
        return full_signature.strip(), ""

    class_part, method_part = full_signature.split(':', 1)
    class_name = class_part.strip()
    method_part = method_part.strip()

    if '(' in method_part:
        method_part = method_part.split('(', 1)[0]

    name_parts = method_part.split()
    if not name_parts:
        return class_name, ""
    function_name = name_parts[-1].strip()
    return class_name, function_name

def _split_camel_case_special(token: str) -> list[str]:
    if not token:
        return []
    matches = re.finditer(r'[A-Z]{2,}(?=[A-Z][a-z]|\d|\W|_|$)|\d+|[A-Z]?[a-z]+|[A-Z]', token)
    return [m.group(0).lower() for m in matches]


def subtokenize(token: str, is_class_name: bool = False, stopwords: set = None) -> list[str]:
    if stopwords is None:
        stopwords = set()
    if is_class_name:
        if token in stopwords or len(token) <= 2:
            return []
    if '_' in token:
        return [part.lower() for part in token.split('_') if part]
    else:
        return _split_camel_case_special(token)
    

