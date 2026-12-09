package org.fingraph;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.fingraph.PatchGraph.GraphUtil;
import org.fingraph.graph.CallEdge;
import org.fingraph.graph.FunctionNode;
import org.fingraph.graph.PartialProgramGraph;
import soot.SootMethod;
import soot.Unit;
import soot.jimple.Stmt;
import soot.toolkits.graph.UnitGraph;

import java.io.FileWriter;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

public class FeatureCollector {
    private final Set<PartialProgramGraph> graphs;

    private final List<String> api_stmt = List.of(
            "android.os.SystemProperties: java.lang.String get(java.lang.String, java.lang.String)",
            "android.os.SystemProperties: int getInt(java.lang.String, int)",
            "android.os.SystemProperties: boolean getBoolean(java.lang.String, boolean)",
            "java.lang.System: java.lang.String getProperty(java.lang.String)",
            "java.lang.System: java.lang.String getProperty(java.lang.String, java.lang.String)",
            "java.lang.System: java.lang.String getenv(java.lang.String)",
            "java.lang.System: java.util.Map getenv()",
            "android.provider.Settings$Global: int getInt(android.content.ContentResolver, java.lang.String)",
            "android.provider.Settings$Global: long getLong(android.content.ContentResolver, java.lang.String)",
            "android.provider.Settings$Global: float getFloat(android.content.ContentResolver, java.lang.String)",
            "android.provider.Settings$Secure: java.lang.String getString(android.content.ContentResolver, java.lang.String)",
            "android.provider.Settings$Secure: int getInt(android.content.ContentResolver, java.lang.String)",
            "android.provider.Settings$Secure: long getLong(android.content.ContentResolver, java.lang.String)",
            "android.provider.Settings$Secure: float getFloat(android.content.ContentResolver, java.lang.String)",
            "android.provider.Settings$System: java.lang.String getString(android.content.ContentResolver, java.lang.String)",
            "android.provider.Settings$System: int getInt(android.content.ContentResolver, java.lang.String)",
            "android.provider.Settings$System: long getLong(android.content.ContentResolver, java.lang.String)",
            "android.provider.Settings$System: float getFloat(android.content.ContentResolver, java.lang.String)"
    );

    public FeatureCollector(Set<PartialProgramGraph> graphs){
        this.graphs = graphs;
    }

    public List<Map<String, Object>> deduplicateGraphs(List<Map<String, Object>> rawGraphs) {
        List<Map<String, Object>> uniqueGraphs = new ArrayList<>();
        Set<String> processedGraphSignatures = new HashSet<>();
        Gson gsonForSignature = new Gson();

        for (Map<String, Object> graphJson : rawGraphs) {
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> nodesJson = (List<Map<String, Object>>) graphJson.get("nodes");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> linksJson = (List<Map<String, Object>>) graphJson.get("links");

            nodesJson.sort(Comparator.comparing(node -> (String) node.get("name")));

            linksJson.sort(Comparator.comparing(link ->
                    (String) link.get("source") + "->" + (String) link.get("target")
            ));

            String graphSignature = gsonForSignature.toJson(graphJson);

            if (!processedGraphSignatures.contains(graphSignature)) {
                processedGraphSignatures.add(graphSignature);
                uniqueGraphs.add(graphJson);
            }
        }

        return uniqueGraphs;
    }

    public void collectFeature(String filePath) {
        List<Map<String, Object>> allGraphs = new ArrayList<>();

        for (PartialProgramGraph graph : graphs) {
            if(graph.getInitialNodes().size() <= 1){
                continue;
            }
            Map<String, Object> graphJson = new LinkedHashMap<>();

            List<Map<String, Object>> nodesJson = new ArrayList<>();
            Set<FunctionNode> nodes = graph.getAllMethods().stream()
                    .map(graph::findFunctionNode)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());

            for (FunctionNode fn : nodes) {
                Map<String, Object> nodeJson = new LinkedHashMap<>();
                SootMethod method = fn.getSootMethod();

                String rawSignature = method.getSignature().
                        replace("<", "").
                        replace(">", "");
                nodeJson.put("name", rawSignature);

                //List<String> apis = new ArrayList<>();
                Map<String, Integer> apis = new LinkedHashMap<>();
                Set<String> stmts = new HashSet<>();
                UnitGraph cfg = fn.getUnitGraph();
                if(cfg != null){
                    for (Unit u : cfg) {
                        Stmt stmt = (Stmt) u;
                        if (stmt.containsInvokeExpr()) {
                            SootMethod target = stmt.getInvokeExpr().getMethod();
                            String sig = target.getSignature().replace("<", "").replace(">", "");
                            // 不放入init
                            if (target.getName().equals("<init>")) {
                                continue;
                            }
                            if (GraphUtil.isSystemMethod(target)) {
                                //apis.add(sig);
                                apis.put(sig, apis.getOrDefault(sig, 0) + 1);
                            }
                            if(api_stmt.contains(sig)){
                                stmts.add(stmt.toString());
                            }
                        }
                    }
                }

                boolean has_source = graph.getInitialNodes().contains(fn);
                //boolean has_sink = fn.equals(graph.getEndNode());
                boolean has_sink = graph.getEndNodes().contains(fn);

                Set<String> sourceApis = new HashSet<>();
                Set<String> sinkApis = new HashSet<>();
                boolean is_native = method.isNative();

                if(has_source){
                    Set<String> signatures = graph.getSourceSignature(fn);
                    if(signatures == null || signatures.isEmpty()){
                        break;
                    }
                    for(String sig : signatures) {
                        apis.putIfAbsent(sig, 1);
                        sourceApis.add(sig);
                    }
                    sourceApis.addAll(stmts);
                }
                if(has_sink){
                    Set<String> signatures = graph.getSinkSignature(fn);
                    if(signatures == null || signatures.isEmpty()){
                        break;
                    }
                    for(String sig : signatures){
                        apis.putIfAbsent(sig, 1);
                        sinkApis.add(sig);
                    }
                }

                nodeJson.put("apis", apis);

                //nodeJson.put("has_source", has_source);
                nodeJson.put("sources", sourceApis);

                //nodeJson.put("has_sink", has_sink);
                nodeJson.put("sink", sinkApis);

                nodeJson.put("is_native", is_native);

                nodesJson.add(nodeJson);
            }

            List<Map<String, Object>> linksJson = new ArrayList<>();
            for (CallEdge edge : graph.getEdges()) {
                Map<String, Object> edgeJson = new LinkedHashMap<>();
                edgeJson.put("source",
                        edge.getSrc().getSootMethod().getSignature().
                        replace("<", "").
                        replace(">", ""));
                edgeJson.put("target",
                        edge.getTgt().getSootMethod().getSignature().
                        replace("<", "").
                        replace(">", ""));
                linksJson.add(edgeJson);
            }

            graphJson.put("nodes", nodesJson);
            graphJson.put("links", linksJson);
            allGraphs.add(graphJson);
        }

        List<Map<String, Object>> uniqueGraphs = deduplicateGraphs(allGraphs);

        // === 3. 写入 JSON 文件 ===
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        try (FileWriter writer = new FileWriter(filePath)) {
            //gson.toJson(allGraphs, writer);
            gson.toJson(uniqueGraphs, writer);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public void collectFeatureWithIndex(String filePath) {
        List<Map<String, Object>> allGraphs = new ArrayList<>();

        for (PartialProgramGraph graph : graphs) {
            if (graph.getInitialNodes().size() <= 1) continue;

            Map<String, Integer> apiIndexMap = new LinkedHashMap<>();
            Map<String, Integer> functionIndexMap = new LinkedHashMap<>();
            AtomicInteger apiCounter = new AtomicInteger();
            AtomicInteger funcCounter = new AtomicInteger();

            Map<String, Object> graphJson = new LinkedHashMap<>();
            List<Map<String, Object>> nodesJson = new ArrayList<>();
            Set<FunctionNode> nodes = graph.getAllMethods().stream()
                    .map(graph::findFunctionNode)
                    .filter(Objects::nonNull)
                    .collect(Collectors.toSet());

            for (FunctionNode fn : nodes) {
                Map<String, Object> nodeJson = new LinkedHashMap<>();
                SootMethod method = fn.getSootMethod();

                String rawSignature = method.getSignature().replace("<", "").replace(">", "");
                int fnIndex = functionIndexMap.computeIfAbsent(rawSignature, k -> funcCounter.getAndIncrement());

                nodeJson.put("name", fnIndex);

                Map<Integer, Integer> apis = new LinkedHashMap<>();
                UnitGraph cfg = fn.getUnitGraph();

                if (cfg != null) {
                    for (Unit u : cfg) {
                        Stmt stmt = (Stmt) u;
                        if (stmt.containsInvokeExpr()) {
                            SootMethod target = stmt.getInvokeExpr().getMethod();
                            if (target.getName().equals("<init>")) continue;
                            if (GraphUtil.isSystemMethod(target)) {
                                String sig = target.getSignature().replace("<", "").replace(">", "");
                                int apiIdx = apiIndexMap.computeIfAbsent(sig, k -> apiCounter.getAndIncrement());
                                apis.put(apiIdx, apis.getOrDefault(apiIdx, 0) + 1);
                            }
                        }
                    }
                }

                boolean has_source = graph.getInitialNodes().contains(fn);
                //boolean has_sink = fn.equals(graph.getEndNode());
                boolean has_sink = graph.getEndNodes().contains(fn);

                Set<Integer> sourceApis = new HashSet<>();
                int sinkApi = -1;
                boolean is_native = method.isNative();

                if (has_source) {
                    Set<String> signatures = graph.getSourceSignature(fn);
                    if (signatures == null) break;

                    for (String sig : signatures) {
                        int idx = apiIndexMap.computeIfAbsent(sig, k -> apiCounter.getAndIncrement());
                        apis.putIfAbsent(idx, 1);
                        sourceApis.add(idx);
                    }
                }

                /*if (has_sink) {
                    String sig = graph.getSinkSignature();
                    sinkApi = apiIndexMap.computeIfAbsent(sig, k -> apiCounter.getAndIncrement());
                    apis.putIfAbsent(sinkApi, 1);
                }*/

                nodeJson.put("apis", apis);
                nodeJson.put("sources", sourceApis);
                nodeJson.put("sink", sinkApi);
                nodeJson.put("is_native", is_native);

                nodesJson.add(nodeJson);
            }

            List<Map<String, Object>> linksJson = new ArrayList<>();
            for (CallEdge edge : graph.getEdges()) {
                Map<String, Object> edgeJson = new LinkedHashMap<>();
                String srcSig = edge.getSrc().getSootMethod().getSignature().replace("<", "").replace(">", "");
                String tgtSig = edge.getTgt().getSootMethod().getSignature().replace("<", "").replace(">", "");

                int srcIdx = functionIndexMap.computeIfAbsent(srcSig, k -> funcCounter.getAndIncrement());
                int tgtIdx = functionIndexMap.computeIfAbsent(tgtSig, k -> funcCounter.getAndIncrement());

                edgeJson.put("source", srcIdx);
                edgeJson.put("target", tgtIdx);
                linksJson.add(edgeJson);
            }

            Map<Integer, String> apiIndexMapReversed = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> e : apiIndexMap.entrySet()) {
                apiIndexMapReversed.put(e.getValue(), e.getKey());
            }

            Map<Integer, String> funcIndexMapReversed = new LinkedHashMap<>();
            for (Map.Entry<String, Integer> e : functionIndexMap.entrySet()) {
                funcIndexMapReversed.put(e.getValue(), e.getKey());
            }

            graphJson.put("api_index_map", apiIndexMapReversed);
            graphJson.put("function_index_map", funcIndexMapReversed);
            graphJson.put("nodes", nodesJson);
            graphJson.put("links", linksJson);

            allGraphs.add(graphJson);
        }

        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        try (FileWriter writer = new FileWriter(filePath)) {
            gson.toJson(allGraphs, writer);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }


}

