package org.fingraph;

import soot.SootMethod;
import soot.jimple.toolkits.callgraph.Edge;

import java.io.*;
import java.util.*;

public class GexfExporter {
    private static Map<String, Set<GraphPruner.UniqueSource>> map;

    public static void setMap(Map<SootMethod, Set<GraphPruner.UniqueSource>> map){
        Map<String, Set<GraphPruner.UniqueSource>> stringMap = new HashMap<>();

        for (Map.Entry<SootMethod, Set<GraphPruner.UniqueSource>> entry : map.entrySet()) {
            String signature = entry.getKey().getSignature();
            stringMap.put(signature, entry.getValue());
        }

        GexfExporter.map = stringMap;
    }

    public static void exportGraphs(
            Map<SootMethod, Set<Edge>> methodEdgeMap,
            BasicGraphGen.SourceSinkFindResult ssfr,
            String outputDir
    ) {
        Set<SootMethod> sourceMethods = ssfr.sourceMethods.keySet();
        Set<SootMethod> sinkMethods = ssfr.sinkMethods.keySet();

        new File(outputDir).mkdirs();

        for (Map.Entry<SootMethod, Set<Edge>> entry : methodEdgeMap.entrySet()) {
            SootMethod root = entry.getKey();
            Set<Edge> edges = entry.getValue();

            String fileName = sanitizeFileName(root.getSignature()) + ".gexf";
            try (PrintWriter writer = new PrintWriter(new FileWriter(new File(outputDir, fileName)))) {
                writer.println("<?xml version=\"1.0\" encoding=\"UTF-8\"?>");
                writer.println("<gexf xmlns=\"http://www.gexf.net/1.2draft\" " +
                        "xmlns:viz=\"http://www.gexf.net/1.2draft/viz\" version=\"1.2\">");
                writer.println("<graph mode=\"static\" defaultedgetype=\"directed\">");

                Set<String> nodes = new HashSet<>();
                Map<String, Set<String>> parentToChildren = new HashMap<>();
                Map<String, Set<String>> childToParents = new HashMap<>();
                for (Edge e : edges) {
                    String srcSig = e.src().getSignature();
                    String tgtSig = e.tgt().getSignature();
                    nodes.add(srcSig);
                    nodes.add(tgtSig);

                    parentToChildren.computeIfAbsent(srcSig, k -> new HashSet<>()).add(tgtSig);
                    childToParents.computeIfAbsent(tgtSig, k -> new HashSet<>()).add(srcSig);
                }
                System.out.println("已收集完成节点和边的关系");

                Map<String, Integer> nodeLevels = new HashMap<>();
                Queue<String> queue = new LinkedList<>();

                for (String node : nodes) {
                    if (!parentToChildren.containsKey(node)) {
                        nodeLevels.put(node, 0);
                        queue.add(node);
                    }
                }

                while (!queue.isEmpty()) {
                    String current = queue.poll();
                    int currentLevel = nodeLevels.get(current);
                    if (childToParents.containsKey(current)) {
                        for (String parent : childToParents.get(current)) {
                            if (!nodeLevels.containsKey(parent)) {
                                nodeLevels.put(parent, currentLevel + 1);
                                queue.add(parent);
                            }
                        }
                    }
                }
                System.out.println("已通过BFS计算完成图的层级关系");

                Map<Integer, List<String>> levelToNodes = new TreeMap<>();
                for (Map.Entry<String, Integer> e : nodeLevels.entrySet()) {
                    levelToNodes.computeIfAbsent(e.getValue(), k -> new ArrayList<>()).add(e.getKey());
                }

                // 写入节点
                writer.println("<nodes>");
                double yGap = 200;
                double xGap = 200;

                for (Map.Entry<Integer, List<String>> e : levelToNodes.entrySet()) {
                    int level = e.getKey();
                    List<String> levelNodes = e.getValue();

                    double y = -level * yGap;
                    int n = levelNodes.size();
                    for (int i = 0; i < n; i++) {
                        String sig = levelNodes.get(i);

                        double x = (i - n / 2.0) * xGap;

                        String color = "0,0,0";
                        if (sourceMethods.stream().anyMatch(m -> m.getSignature().equals(sig))) {
                            color = "255,0,0";
                        } else if (root.getSignature().equals(sig)) {
                            color = "0,0,255";
                        }

                        String[] rgb = color.split(",");
                        writer.printf(
                                "<node id=\"%s\" label=\"%s\">\n" +
                                        "<viz:color r=\"%s\" g=\"%s\" b=\"%s\"/>\n" +
                                        "<viz:position x=\"%.1f\" y=\"%.1f\" z=\"0.0\"/>\n" +
                                        "</node>%n",
                                //escapeXml(sig), escapeXml(String.valueOf(map.get(sig) != null ? map.get(sig).size() : 0)),
                                escapeXml(sig), escapeXml(sig),
                                rgb[0], rgb[1], rgb[2],
                                x, y
                        );
                    }
                }

                writer.println("</nodes>");

                // 写入边
                writer.println("<edges>");
                int edgeId = 0;
                for (Edge e : edges) {
                    String srcSig = e.src().getSignature();
                    String tgtSig = e.tgt().getSignature();
                    writer.printf(
                            "<edge id=\"%d\" source=\"%s\" target=\"%s\"/>%n",
                            edgeId++, escapeXml(srcSig), escapeXml(tgtSig)
                    );
                }
                writer.println("</edges>");

                writer.println("</graph>");
                writer.println("</gexf>");
            } catch (Exception e){
                System.out.println("catch some exception: " + e);
            }
        }
    }

    private static String sanitizeFileName(String sig) {
        return sig.replaceAll("[<>:\"/\\\\|?*]", "_");
    }

    private static String escapeXml(String text) {
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }
}
