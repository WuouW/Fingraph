package org.fingraph;

import soot.*;
import soot.jimple.toolkits.callgraph.CallGraph;
import soot.jimple.toolkits.callgraph.Edge;
import soot.jimple.infoflow.sourcesSinks.definitions.ISourceSinkDefinition;
import org.fingraph.BasicGraphGen.SourceSinkFindResult;

import java.util.*;
import java.util.stream.Collectors;


public class GraphPruner {
    private int MAX_DEPTH = 10;
    private int PATH_SCORE = 3;
    private int REMAIN_SCORE = 2;
    private int GAP_THRESHOLD = 1;

    public record UniqueSource(ISourceSinkDefinition definition, SootMethod container) {}

    private final SourceSinkFindResult ssfr;
    private final Map<SootMethod, Set<UniqueSource>> sourceScoreMap;


    public GraphPruner(SourceSinkFindResult ssfr, Map<SootMethod, Set<Edge>> originalGraphs) {
        this.ssfr = ssfr;

        Set<Edge> mergedEdges = new HashSet<>();
        for (Set<Edge> edgeSet : originalGraphs.values()) {
            mergedEdges.addAll(edgeSet);
        }

        this.sourceScoreMap = computeSourceScores(mergedEdges);
    }

    public Map<SootMethod, Set<Edge>> pruneGraphs(Map<SootMethod, Set<Edge>> originalGraphs) {
        Map<SootMethod, Set<Edge>> prunedGraphs = new HashMap<>();

        for (Map.Entry<SootMethod, Set<Edge>> entry : originalGraphs.entrySet()) {
            SootMethod sinkContainer = entry.getKey();
            Set<Edge> originalEdges = entry.getValue();
            originalEdges = deduplicateEdges(originalEdges);

            if (originalEdges.isEmpty()) {
                continue;
            }

            Map<SootMethod, Set<Edge>> reverseEdgeAdjMap = buildReverseEdgeAdjacencyMap(originalEdges);

            Set<Edge> goodEdges = new HashSet<>();

            List<List<Edge>> allPathsOfEdges = findAllPathsToSink(
                    sinkContainer, originalEdges, reverseEdgeAdjMap, MAX_DEPTH
            );
            for (List<Edge> edgePath : allPathsOfEdges) {
                if (isPathValid(edgePath)) {
                    goodEdges.addAll(edgePath);
                }
            }
            goodEdges = pruneRedundantLeaves(goodEdges, sinkContainer);
            goodEdges = addSourceNodes(goodEdges, sinkContainer);
            goodEdges = leafNodesPruning(goodEdges, this.ssfr.sourceMethods.keySet() ,sinkContainer);

            prunedGraphs.put(sinkContainer, goodEdges);
        }
        return prunedGraphs;
    }

    private Map<SootMethod, Set<UniqueSource>> computeSourceScores(Set<Edge> mergedGraphEdges) {
        Map<SootMethod, Set<UniqueSource>> scores = new HashMap<>();
        Set<SootMethod> nodesInGraph = new HashSet<>();
        for(Edge edge : mergedGraphEdges) {
            nodesInGraph.add(edge.src());
            nodesInGraph.add(edge.tgt());
        }

        ssfr.sourceMethods.forEach((container, definitions) -> {
            if (nodesInGraph.contains(container)) {
                Set<UniqueSource> uniqueSources = scores.computeIfAbsent(container, k -> new HashSet<>());
                for (ISourceSinkDefinition def : definitions) {
                    uniqueSources.add(new UniqueSource(def, container));
                }
            }
        });

        Map<SootMethod, Set<SootMethod>> reverseAdjMap = buildReverseAdjacencyMap(mergedGraphEdges);
        Queue<SootMethod> queue = new LinkedList<>(scores.keySet());
        Set<SootMethod> visitedForQueue = new HashSet<>(scores.keySet());

        while (!queue.isEmpty()) {
            SootMethod current = queue.poll();
            Set<UniqueSource> currentScore = scores.getOrDefault(current, Collections.emptySet());
            if (currentScore.isEmpty()) continue;

            Set<SootMethod> callers = reverseAdjMap.getOrDefault(current, Collections.emptySet());
            for (SootMethod caller : callers) {
                if (ssfr.sinkMethods.containsKey(caller)) {
                    continue;
                }
                Set<UniqueSource> callerScore = scores.computeIfAbsent(caller, k -> new HashSet<>());
                if (callerScore.addAll(currentScore)) {
                    if (visitedForQueue.add(caller)) {
                        queue.add(caller);
                    }
                }
            }
        }
        return scores;
    }

    public Set<Edge> deduplicateEdges(Set<Edge> originalEdges) {
        record MethodPair(SootMethod src, SootMethod tgt) {}

        if (originalEdges == null || originalEdges.isEmpty()) {
            return new HashSet<>();
        }

        Map<MethodPair, Edge> uniqueEdgesMap = new HashMap<>();

        for (Edge edge : originalEdges) {
            MethodPair pair = new MethodPair(edge.src(), edge.tgt());
            uniqueEdgesMap.putIfAbsent(pair, edge);
        }

        return new HashSet<>(uniqueEdgesMap.values());
    }

    private boolean isPathValid(List<Edge> edgePath) {
        if (edgePath.isEmpty()) {
            return false;
        }

        List<SootMethod> nodePath = new ArrayList<>();
        nodePath.add(edgePath.get(0).src());
        edgePath.forEach(edge -> nodePath.add(edge.tgt()));
//        nodePath.add(edgePath.get(0).tgt());
//        edgePath.forEach(edge -> nodePath.add(edge.src()));
        Collections.reverse(nodePath);

        if (nodePath.size() < 2) {
            return false;
        }

        Set<UniqueSource> totalSourcesOnPath = new HashSet<>();
        for (SootMethod node : nodePath) {
            totalSourcesOnPath.addAll(this.sourceScoreMap.getOrDefault(node, Collections.emptySet()));
        }
        if (totalSourcesOnPath.size() <= PATH_SCORE) {
            return false;
        }

        int gapCounter = 0;
        Set<UniqueSource> addedSource = new HashSet<>();
        Set<UniqueSource> remainingSources = new HashSet<>(totalSourcesOnPath);
        for (int i = 0; i < nodePath.size(); i++) {
            SootMethod node = nodePath.get(i);
            Set<UniqueSource> nodeScore = this.sourceScoreMap.getOrDefault(node, Collections.emptySet());

            boolean changed = addedSource.addAll(nodeScore);

            if(i==0){
                continue;
            }

            if (!changed) {
                gapCounter++;
                if (gapCounter >= GAP_THRESHOLD) {
                    remainingSources.removeAll(addedSource);
                    if (remainingSources.size() <= REMAIN_SCORE) {
                        List<Edge> filteredEdges;
                        filteredEdges = prunePath(edgePath, nodePath, 0, i + 1 - gapCounter);
                        edgePath.clear();
                        edgePath.addAll(filteredEdges);
                        return true;
                    }
                }
                if(i == nodePath.size()-1 && gapCounter>0){
                    List<Edge> filteredEdges;
                    filteredEdges = prunePath(edgePath, nodePath, 0, i + 1 - gapCounter);
                    edgePath.clear();
                    edgePath.addAll(filteredEdges);
                    return true;
                }
            } else {
                if (addedSource.size() == totalSourcesOnPath.size()){
                    List<Edge> filteredEdges;
                    filteredEdges = prunePath(edgePath, nodePath, 0, i + 1);
                    edgePath.clear();
                    edgePath.addAll(filteredEdges);
                    return true;
                }
                gapCounter = 0;
            }
        }
        return true;
    }

    private List<Edge> prunePath(List<Edge> edgePath, List<SootMethod> nodePath, int start, int end){
        Set<SootMethod> visited = new HashSet<>(nodePath.subList(start, end));
        List<Edge> filteredEdges = new ArrayList<>();
        for (Edge e : edgePath) {
            if (visited.contains(e.src()) && visited.contains(e.tgt())) {
                filteredEdges.add(e);
            }
        }
        return filteredEdges;
    }

    public Set<Edge> pruneRedundantLeaves(Set<Edge> goodEdges, SootMethod sinkContainer) {
        Set<Edge> currentEdges = new HashSet<>(goodEdges);

        while (true) {
            boolean prunedInThisIteration = false;

            Map<SootMethod, Set<SootMethod>> reverseAdjMap = buildReverseAdjacencyMap(currentEdges);

            Map<SootMethod, Set<SootMethod>> forwardAdjMap = buildForwardAdjacencyMap(currentEdges);

            Set<SootMethod> leafNodes = new HashSet<>();
            for (SootMethod node : forwardAdjMap.keySet()) {
                if (!reverseAdjMap.containsKey(node) || reverseAdjMap.get(node).isEmpty()) {
                    leafNodes.add(node);
                }
            }

            for (SootMethod leaf : leafNodes) {
                if(leaf == sinkContainer){
                    continue;
                }

                Set<UniqueSource> leafScore = this.sourceScoreMap.getOrDefault(leaf, Collections.emptySet());

                if (leafScore.isEmpty()) {
                    continue;
                }

                Set<SootMethod> children = forwardAdjMap.getOrDefault(leaf, Collections.emptySet());

                if (children.isEmpty()) {
                    continue;
                }

                Set<UniqueSource> unionOfChildScores = new HashSet<>();
                for (SootMethod child : children) {
                    unionOfChildScores.addAll(this.sourceScoreMap.getOrDefault(child, Collections.emptySet()));
                }

                if (unionOfChildScores.containsAll(leafScore)) {
                    currentEdges.removeIf(edge -> edge.src().equals(leaf));
                    prunedInThisIteration = true;

                    break;
                }
            }

            if (!prunedInThisIteration) {
                break;
            }
        }

        return currentEdges;
    }


    private Set<Edge> addSourceNodes(Set<Edge> goodEdges, SootMethod sinkContainer) {
        CallGraph cg = Scene.v().getCallGraph();
        Set<Edge> finalEdges = new HashSet<>(goodEdges);
        Set<UniqueSource> processedSources = new HashSet<>();

        if (goodEdges.isEmpty()) {
            return finalEdges;
        }

        Map<SootMethod, Set<SootMethod>> reverseAdjMap = buildReverseAdjacencyMap(goodEdges);

        Queue<SootMethod> queue = new LinkedList<>();
        Set<SootMethod> visited = new HashSet<>();

        queue.add(sinkContainer);
        visited.add(sinkContainer);

        while (!queue.isEmpty()) {
            SootMethod currentNode = queue.poll();

            Set<UniqueSource> sourcesForNode = this.sourceScoreMap.getOrDefault(currentNode, Collections.emptySet());

            if (!sourcesForNode.isEmpty()) {
                Set<UniqueSource> sourcesAdd = new HashSet<>();
                //Set<SootMethod> containerMethods = new HashSet<>();
                Map<SootMethod, Set<ISourceSinkDefinition>> containerMethods = new HashMap<>();
                for(UniqueSource uniqueSource : sourcesForNode){
                    if(!processedSources.contains(uniqueSource)) {
                        containerMethods.computeIfAbsent(
                                uniqueSource.container,
                                k -> new HashSet<>()
                        ).add(uniqueSource.definition);
                    }
                }
                if(containerMethods.size() > 2) {
                    sourcesAdd = sourcesForNode;
                } else {
                    for (UniqueSource uniqueSource : sourcesForNode) {
                        if(!containerMethods.isEmpty() &&
                                !(containerMethods.get(uniqueSource.container) ==null) &&
                                !containerMethods.get(uniqueSource.container).isEmpty() &&
                                containerMethods.get(uniqueSource.container).size() > 2
                        ) {
                            sourcesAdd.add(uniqueSource);
                        }
                    }
                }

                for (UniqueSource uniqueSource : sourcesAdd) {
                    if (processedSources.add(uniqueSource)) {
                        SootMethod sourceContainer = uniqueSource.container();
                        if (sourceContainer.equals(currentNode)) {
                            continue;
                        }
                        List<Edge> shortestPath = findShortestPath(sourceContainer, currentNode, cg);
                        if (shortestPath != null) {
                            finalEdges.addAll(shortestPath);
                        }
                    }
                }
            }

            Set<SootMethod> parents = reverseAdjMap.getOrDefault(currentNode, Collections.emptySet());
            for (SootMethod parent : parents) {
                if (visited.add(parent)) {
                    queue.add(parent);
                }
            }
        }

        return finalEdges;
    }


    private List<Edge> findShortestPath(SootMethod start, SootMethod end, CallGraph cg) {
        if (start.equals(end)) {
            return Collections.emptyList();
        }

        Queue<SootMethod> queue = new LinkedList<>();
        Map<SootMethod, Edge> parentEdgeMap = new HashMap<>();
        Set<SootMethod> visited = new HashSet<>();

        queue.add(start);
        visited.add(start);

        SootMethod current = null;
        boolean found = false;

        while (!queue.isEmpty()) {
            current = queue.poll();
            if (current.equals(end)) {
                found = true;
                break;
            }

            Iterator<Edge> edges = cg.edgesInto(current);
            while (edges.hasNext()) {
                Edge edge = edges.next();
                SootMethod caller = edge.src();
                if (visited.add(caller)) {
                    parentEdgeMap.put(caller, edge);
                    queue.add(caller);
                }
            }
        }

        if (found) {
            LinkedList<Edge> path = new LinkedList<>();
            SootMethod step = end;
            while (parentEdgeMap.containsKey(step)) {
                Edge edge = parentEdgeMap.get(step);
                path.addFirst(edge);
                step = edge.tgt();
            }
            return path;
        }

        return null;
    }


    public Set<Edge> leafNodesPruning(
            Set<Edge> goodEdges,
            Set<SootMethod> sourceContainers,
            SootMethod sinkContainer
    ) {
        if (goodEdges == null || goodEdges.isEmpty()) {
            return new HashSet<>();
        }

        Set<Edge> currentEdges = new HashSet<>(goodEdges);

        while (true) {

            if (currentEdges.isEmpty()) {
                break;
            }

            boolean prunedInThisIteration = false;

            Set<SootMethod> allNodesInGraph = new HashSet<>();
            Map<SootMethod, Set<Edge>> outgoingEdges = buildEdgeAdjacencyMap(currentEdges);
            Map<SootMethod, Set<Edge>> incomingEdges = buildReverseEdgeAdjacencyMap(currentEdges);
            allNodesInGraph.addAll(outgoingEdges.keySet());
            allNodesInGraph.addAll(incomingEdges.keySet());

            Set<SootMethod> nodesToRemove = new HashSet<>();
            for (SootMethod node : allNodesInGraph) {
                boolean hasNoInEdges = !incomingEdges.containsKey(node) || incomingEdges.get(node).isEmpty();
                boolean hasNoOutEdges = !outgoingEdges.containsKey(node) || outgoingEdges.get(node).isEmpty();

                //if (hasNoOutEdges || hasNoInEdges) {
                if (hasNoOutEdges) {
                    boolean isSink = node.equals(sinkContainer);
                    boolean hasSourceScore = sourceContainers.contains(node);

                    if (!isSink && !hasSourceScore) {
                        nodesToRemove.add(node);
                    }
                }
                if (hasNoInEdges) {
                    Set<Edge> childrenEdges = outgoingEdges.get(node);

                    boolean isSink = node.equals(sinkContainer);
                    boolean hasSourceScore = sourceContainers.contains(node);

                    if (childrenEdges == null ||
                            (childrenEdges.size()<=1 && !isSink && !hasSourceScore)
                    ) {
                        nodesToRemove.add(node);
                    }
                }
            }

            if (!nodesToRemove.isEmpty()) {
                currentEdges.removeIf(edge ->
                        nodesToRemove.contains(edge.src()) || nodesToRemove.contains(edge.tgt())
                );
                prunedInThisIteration = true;
            }

            if (!prunedInThisIteration) {
                break;
            }
        }

        return currentEdges;
    }

    public List<List<Edge>> findAllPathsToSink(
            SootMethod sinkContainer,
            Set<Edge> originalEdges,
            Map<SootMethod, Set<Edge>> reverseEdgeAdjMap,
            int maxDepth
    ) {
        List<List<Edge>> allPaths = new ArrayList<>();
        findPathsRecursive(
                sinkContainer, reverseEdgeAdjMap, new LinkedList<>(),
                allPaths, new HashSet<>(), maxDepth
        );
        return allPaths;
    }


    private void findPathsRecursive(
            SootMethod currentNode,
            Map<SootMethod, Set<Edge>> reverseEdgeAdjMap,
            LinkedList<Edge> currentPath,
            List<List<Edge>> allPaths,
            Set<SootMethod> visitedInCurrentPath,
            int maxDepth
    ) {
        if (currentPath.size() > maxDepth) {
            return;
        }

        if (visitedInCurrentPath.contains(currentNode)) {
            return;
        }

        visitedInCurrentPath.add(currentNode);

        Set<Edge> parentEdges = reverseEdgeAdjMap.getOrDefault(currentNode, Collections.emptySet());

        if (parentEdges.isEmpty()) {
            if (!currentPath.isEmpty()) {
                allPaths.add(new ArrayList<>(currentPath));
            }
        } else {
            for (Edge edge : parentEdges) {
                SootMethod parentNode = edge.src();
                currentPath.addFirst(edge);
                findPathsRecursive(
                        parentNode, reverseEdgeAdjMap, currentPath,
                        allPaths, visitedInCurrentPath, maxDepth
                );
                currentPath.removeFirst();
            }
        }

        visitedInCurrentPath.remove(currentNode);
    }

    private List<List<Edge>> findAllEdgePathsFromLeaf(SootMethod leaf, SootMethod sink, Map<SootMethod, Set<Edge>> edgeAdjMap) {
        List<List<Edge>> allPaths = new ArrayList<>();
        findEdgePathsRecursive(leaf, sink, edgeAdjMap, new LinkedList<>(), allPaths);
        return allPaths;
    }

    private void findEdgePathsRecursive(SootMethod current, SootMethod sink, Map<SootMethod, Set<Edge>> edgeAdjMap, LinkedList<Edge> currentPath, List<List<Edge>> allPaths) {
        if (current.equals(sink)) {
            allPaths.add(new ArrayList<>(currentPath));
            return;
        }
        for (Edge edge : edgeAdjMap.getOrDefault(current, Collections.emptySet())) {
            SootMethod neighbor = edge.tgt();
            if (currentPath.stream().map(Edge::tgt).noneMatch(n -> n.equals(neighbor))) {
                currentPath.addLast(edge);
                findEdgePathsRecursive(neighbor, sink, edgeAdjMap, currentPath, allPaths);
                currentPath.removeLast();
            }
        }
    }

    private Set<SootMethod> findLeafNodes(Set<Edge> originalEdges) {
        Set<SootMethod> sources = originalEdges.stream().map(Edge::src).collect(Collectors.toSet());
        Set<SootMethod> targets = originalEdges.stream().map(Edge::tgt).collect(Collectors.toSet());
        sources.removeAll(targets);
        return sources;
    }

    private Map<SootMethod, Set<Edge>> buildEdgeAdjacencyMap(Set<Edge> edges) {
        Map<SootMethod, Set<Edge>> map = new HashMap<>();
        for (Edge edge : edges) {
            map.computeIfAbsent(edge.src(), k -> new HashSet<>()).add(edge);
        }
        return map;
    }

    private Map<SootMethod, Set<SootMethod>> buildForwardAdjacencyMap(Set<Edge> edges) {
        Map<SootMethod, Set<SootMethod>> map = new HashMap<>();
        for (Edge edge : edges) {
            map.computeIfAbsent(edge.src(), k -> new HashSet<>()).add(edge.tgt());
        }
        return map;
    }

    private Map<SootMethod, Set<Edge>> buildReverseEdgeAdjacencyMap(Set<Edge> edges) {
        Map<SootMethod, Set<Edge>> map = new HashMap<>();
        for (Edge edge : edges) {
            map.computeIfAbsent(edge.tgt(), k -> new HashSet<>()).add(edge);
        }
        return map;
    }

    private Map<SootMethod, Set<SootMethod>> buildReverseAdjacencyMap(Set<Edge> edges) {
        Map<SootMethod, Set<SootMethod>> map = new HashMap<>();
        for (Edge edge : edges) {
            map.computeIfAbsent(edge.tgt(), k -> new HashSet<>()).add(edge.src());
        }
        return map;
    }


    public Map<SootMethod, Set<UniqueSource>> getSourceScoreMap(){
        return sourceScoreMap;
    }
}
