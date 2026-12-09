package org.fingraph;

import org.fingraph.PatchGraph.GraphUtil;
import soot.*;
import soot.jimple.FieldRef;
import soot.jimple.InvokeExpr;
import soot.jimple.Stmt;
import soot.jimple.infoflow.sourcesSinks.definitions.FieldSourceSinkDefinition;
import soot.jimple.infoflow.sourcesSinks.definitions.ISourceSinkDefinition;
import soot.jimple.infoflow.sourcesSinks.definitions.MethodSourceSinkDefinition;
import soot.jimple.infoflow.util.SystemClassHandler;
import soot.jimple.toolkits.callgraph.CallGraph;
import soot.jimple.toolkits.callgraph.Edge;
import soot.jimple.toolkits.callgraph.ReachableMethods;
import soot.toolkits.graph.BriefUnitGraph;
import soot.toolkits.graph.MHGDominatorsFinder;
import soot.toolkits.graph.UnitGraph;

import java.util.*;

public class BasicGraphGen {

    public class SourceSinkFindResult {
        public Map<SootMethod, Set<ISourceSinkDefinition>> sourceMethods = new HashMap<>();
        public Map<SootMethod, Set<ISourceSinkDefinition>> sinkMethods = new HashMap<>();

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append("=== Source Methods ===\n");
            for (Map.Entry<SootMethod, Set<ISourceSinkDefinition>> entry : sourceMethods.entrySet()) {
                sb.append("Method: ").append(entry.getKey().getSignature()).append("\n");
                for (ISourceSinkDefinition def : entry.getValue()) {
                    sb.append("  Source: ").append(def.toString()).append("\n");
                }
            }
            sb.append("\n=== Sink Methods ===\n");
            for (Map.Entry<SootMethod, Set<ISourceSinkDefinition>> entry : sinkMethods.entrySet()) {
                sb.append("Method: ").append(entry.getKey().getSignature()).append("\n");
                for (ISourceSinkDefinition def : entry.getValue()) {
                    sb.append("  Sink: ").append(def.toString()).append("\n");
                }
            }
            return sb.toString();
        }

    }

    public class SourceSinkIndex {
        public final Map<String, ISourceSinkDefinition> methodSources = new HashMap<>();
        public final Map<String, ISourceSinkDefinition> fieldSources = new HashMap<>();

        public SourceSinkIndex(Collection<? extends ISourceSinkDefinition> sourceDefs) {
            for (ISourceSinkDefinition def : sourceDefs) {
                if (def instanceof MethodSourceSinkDefinition) {
                    methodSources.put(def.toString(), def);
                } else if (def instanceof FieldSourceSinkDefinition) {
                    fieldSources.put(((FieldSourceSinkDefinition) def).getFieldSignature(), def);
                } else {
                    methodSources.put(def.toString(), def);
                }
            }
        }
    }


    public SourceSinkFindResult findSourcesAndSinks(
            Collection<? extends ISourceSinkDefinition> sources,
            Collection<? extends ISourceSinkDefinition> sinks
    ) {
        SourceSinkFindResult sourceSinkFindResult = new SourceSinkFindResult();

        SourceSinkIndex sourceIndex = new SourceSinkIndex(sources);

        for(SootMethod sm : getMethodsForSeeds()){
            scanMethodForSourcesSinks(sm, sourceSinkFindResult, sourceIndex, sinks);
        }

        return sourceSinkFindResult;
    }

    private Set<SootMethod> getMethodsForSeeds(){
        Set<SootMethod> sootMethods = new HashSet<>();
        if (Scene.v().hasCallGraph()) {
            ReachableMethods reachableMethods = Scene.v().getReachableMethods();
            reachableMethods.update();
            for (Iterator<MethodOrMethodContext> iter = reachableMethods.listener(); iter.hasNext();) {
                SootMethod sm = iter.next().method();
                if (isValidSeedMethod(sm))
                    sootMethods.add(sm);
            }
        }
        return sootMethods;
    }

    private boolean isValidSeedMethod(SootMethod sm) {
        String className = sm.getDeclaringClass().getName();
        if(SystemClassHandler.v().isClassInSystemPackage(className) || GraphUtil.isSystemMethod(sm)){
            return false;
        } else if (className.contains("dummyMain") || sm.getSignature().contains("dummyMain")) {
            return false;
        }
        return true;
    }

    private void scanMethodForSourcesSinks(
            SootMethod sm,
            SourceSinkFindResult ssfr,
            SourceSinkIndex sourceIndex,
            Collection<? extends ISourceSinkDefinition> sinks
    ) {
        if (!sm.hasActiveBody())
            return;

        PatchingChain<Unit> units = sm.getActiveBody().getUnits();
        for (Unit u : units) {
            if (!(u instanceof Stmt stmt))
                continue;

            ISourceSinkDefinition matchedSource = scanStmtForSource(stmt, sourceIndex);
            if (matchedSource != null) {
                ssfr.sourceMethods
                        .computeIfAbsent(sm, k -> new HashSet<>())
                        .add(matchedSource);
            }
            ISourceSinkDefinition matchedSink = scanStmtForSink(stmt, sinks);
            if (matchedSink != null) {
                ssfr.sinkMethods
                        .computeIfAbsent(sm, k -> new HashSet<>())
                        .add(matchedSink);
            }
        }
    }


    private ISourceSinkDefinition scanStmtForSource(
            Stmt stmt,
            SourceSinkIndex sourceIndex
    ) {
        if (stmt.containsInvokeExpr()) {
            SootMethod invokedMethod = stmt.getInvokeExpr().getMethod();
            String sig = invokedMethod.getSignature();
            ISourceSinkDefinition matched = sourceIndex.methodSources.get(sig);
            if (matched != null) return matched;
        }
        for (ValueBox vb : stmt.getUseAndDefBoxes()) {
            Value v = vb.getValue();
            if (v instanceof FieldRef) {
                SootField field = ((FieldRef) v).getField();
                String fieldSig = field.getSignature();  // e.g., "<android.os.Build$VERSION: java.lang.String RELEASE>"
                ISourceSinkDefinition matched = sourceIndex.fieldSources.get(fieldSig);
                if (matched != null) return matched;
            }
        }
        return null;
    }

    private ISourceSinkDefinition scanStmtForSink(
            Stmt stmt,
            Collection<? extends ISourceSinkDefinition> sinkDefs
    ) {
        if (!stmt.containsInvokeExpr())
            return null;
        String sig = stmt.getInvokeExpr().getMethod().getSignature();
        for (ISourceSinkDefinition def : sinkDefs) {
            if (sig.equals(def.toString())) {
                return def;
            }
        }
        return null;
    }

    private void extractNetworkSinks(
            SourceSinkFindResult ssfr,
            Map<SootMethod, Set<ISourceSinkDefinition>> networkSinks,
            Set<SootMethod> otherSinkContainers
    ){
        final Set<String> networkSinkSignatures = new HashSet<>(Arrays.asList(
                "<java.net.HttpURLConnection: java.io.OutputStream getOutputStream()>",
                "<java.net.Socket: java.io.OutputStream getOutputStream()>",
                "<java.net.URLConnection: java.io.OutputStream getOutputStream()>",
                "<javax.net.ssl.HttpsURLConnection: java.io.OutputStream getOutputStream()>",
                "<okhttp3.Call: okhttp3.Response execute()>",
                "<okhttp3.Call: void enqueue(okhttp3.Callback)>"
        ));

        ssfr.sinkMethods.forEach((container, definitions) -> {
            boolean isNetworkSink = false;
            for (ISourceSinkDefinition def : definitions) {
                String cleanSignature = def.toString();
                if (networkSinkSignatures.contains(cleanSignature)) {
                    isNetworkSink = true;
                    break;
                }
            }
            if (isNetworkSink) {
                networkSinks.put(container, definitions);
            } else {
                otherSinkContainers.add(container);
            }
        });
    }

    private boolean isValidAncestorMethod(SootMethod sm) {
        String className = sm.getDeclaringClass().getName();
        String methodName = sm.getName();
        if (Objects.equals(className, "dummyMainClass") &&
                Objects.equals(methodName, "dummyMainMethod")) {
            return false;
        }
        return !SystemClassHandler.v().isClassInSystemPackage(className) && !GraphUtil.isSystemMethod(sm);
    }


    public Map<SootMethod, Set<Edge>> findSinkCentricGraphs(
            SourceSinkFindResult ssfr,
            Set<SootMethod> otherSinkContainers
    ) {
        Map<SootMethod, Set<ISourceSinkDefinition>> networkSinks = new HashMap<>();
        extractNetworkSinks(ssfr, networkSinks, otherSinkContainers);
        if(networkSinks.isEmpty()){
            return new HashMap<>();
        }

        CallGraph cg = Scene.v().getCallGraph();
        Map<SootMethod, Set<Edge>> finalSinkGraphs = new HashMap<>();

        System.out.println("Pre-calculating and caching all multi-path ancestor-to-sink routes...");
        Map<SootMethod, Map<SootMethod, List<List<Edge>>>> sinkToAncestorMultiPathsMap =
                computeSinkAncestorMultiPaths(networkSinks.keySet(), cg);
        System.out.println("Path caching complete.");

        int sourceCounter = 0;
        int totalSources = ssfr.sourceMethods.keySet().size();
        System.out.println("Starting to process " + totalSources + " sources...");
        for (SootMethod sourceContainer : ssfr.sourceMethods.keySet()) {
            sourceCounter++;
            System.out.println("Processing source " + sourceCounter + "/" + totalSources + "...");

            findAndMergeMultiPathsOnTheFly2(
                    sourceContainer,
                    sinkToAncestorMultiPathsMap,
                    finalSinkGraphs,
                    cg
            );
        }
        System.out.println("Processing complete.");
        return finalSinkGraphs;
    }

    private void findAndMergeMultiPathsOnTheFly2(
            SootMethod sourceContainer,
            Map<SootMethod, Map<SootMethod, List<List<Edge>>>> sinkToAncestorMultiPathsMap,
            Map<SootMethod, Set<Edge>> finalSinkGraphs,
            CallGraph cg
    ) {
        final int MAX_DEPTH = 11;
        final int MAX_EDGE_PER_NODE = 10;

        Map<SootMethod, Set<Edge>> childToParentEdgesMap = new HashMap<>();
        Set<SootMethod> allUpstreamNodes = new HashSet<>();
        Queue<SootMethod> queue = new LinkedList<>();

        Map<SootMethod, Integer> depthMap = new HashMap<>();

        queue.add(sourceContainer);
        allUpstreamNodes.add(sourceContainer);
        depthMap.put(sourceContainer, 0);

        Map<SootMethod, List<List<Edge>>> sourcePathCache = new HashMap<>();

        while (!queue.isEmpty()) {
            SootMethod current = queue.poll();

            int currentDepth = depthMap.get(current);
            if (currentDepth >= MAX_DEPTH) {
                continue;
            }

            Iterator<Edge> edges = cg.edgesInto(current);
            int edgeNum = 0;
            while (edges.hasNext()) {
                edgeNum++;
                if(edgeNum > MAX_EDGE_PER_NODE){
                    break;
                }

                Edge edge = edges.next();
                SootMethod caller = edge.src();
                if (!isValidAncestorMethod(caller)) {
                    continue;
                }
                childToParentEdgesMap.computeIfAbsent(current, k -> new HashSet<>()).add(edge);
                boolean isNewNode = allUpstreamNodes.add(caller);
                boolean hasAddNode = false;
                for (Map.Entry<SootMethod, Map<SootMethod, List<List<Edge>>>> entry :
                        sinkToAncestorMultiPathsMap.entrySet())
                {
                    SootMethod sinkContainer = entry.getKey();
                    Map<SootMethod, List<List<Edge>>> cachedPathsToSink = entry.getValue();
                    if (!cachedPathsToSink.containsKey(caller)) {
                        if(isNewNode && !hasAddNode){
                            queue.add(caller);
                            depthMap.put(caller, currentDepth + 1);
                            hasAddNode = true;
                            continue;
                        }
                    } else {
                        List<List<Edge>> allPathsToSink = cachedPathsToSink.get(caller);

                        List<List<Edge>> allPathsToSource = sourcePathCache.computeIfAbsent(
                                caller,
                                k -> reconstructAllUpwardPaths(sourceContainer, k, childToParentEdgesMap)
                        );

                        SootMethod sourceCallSite = current;
                        if(allPathsToSink.size()==0 ||
                                allPathsToSink.get(0)==null ||
                                allPathsToSink.get(0).size()==0
                        ) {
                            continue;
                        }
                        SootMethod sinkCallSite = allPathsToSink
                                .get(0)
                                .get(0).tgt();

                        boolean prune = false;
                        if (!caller.equals(sourceContainer) &&
                                !caller.equals(sinkContainer) &&
                                !sourceCallSite.equals(sinkCallSite)
                        ) {
                            if (isSinkCallDominatingSourceCall(caller, sourceCallSite, sinkCallSite)) {
                                prune = true;
                            }
                        }
                        if (prune) {
                            continue;
                        }

                        if (!allPathsToSource.isEmpty() && !allPathsToSink.isEmpty()) {
                            Set<Edge> graphForSink = finalSinkGraphs.computeIfAbsent(
                                    sinkContainer,
                                    k -> new HashSet<>()
                            );
                            for (List<Edge> pathToSource : allPathsToSource) {
                                graphForSink.addAll(pathToSource);
                            }
                            for (List<Edge> pathToSink : allPathsToSink) {
                                graphForSink.addAll(pathToSink);
                            }
                        }
                    }
                }
            }
        }
    }

    public static boolean isSinkCallDominatingSourceCall(
            SootMethod ancestorMethod,
            SootMethod sourceCallSite,
            SootMethod sinkCallSite
    ) {
        if (!ancestorMethod.isConcrete() || !ancestorMethod.hasActiveBody()) {
            return false;
        }

        Unit u_source = null;
        Unit u_sink = null;

        for (Unit unit : ancestorMethod.getActiveBody().getUnits()) {
            if (unit instanceof Stmt stmt) {
                if (stmt.containsInvokeExpr()) {
                    InvokeExpr invokeExpr = stmt.getInvokeExpr();
                    SootMethod callee = invokeExpr.getMethod();
                    if (callee.equals(sourceCallSite)) {
                        u_source = unit;
                    }
                    if (callee.equals(sinkCallSite)) {
                        u_sink = unit;
                    }
                }
            }
        }

        if (u_source == null || u_sink == null) {
            return false;
        }

        if (u_source == u_sink) {
            return false;
        }

        // 2. 构建CFG
        UnitGraph cfg = new BriefUnitGraph(ancestorMethod.getActiveBody());

        MHGDominatorsFinder<Unit> dominatorFinder = new MHGDominatorsFinder<>(cfg);

        return dominatorFinder.isDominatedBy(u_source, u_sink);
    }

    private void findAndMergeMultiPathsOnTheFly(
            SootMethod sourceContainer,
            Map<SootMethod, Map<SootMethod, List<List<Edge>>>> sinkToAncestorMultiPathsMap,
            Map<SootMethod, Set<Edge>> finalSinkGraphs,
            CallGraph cg
    ) {

        Map<SootMethod, Set<Edge>> childToParentEdgesMap = new HashMap<>();
        Set<SootMethod> allUpstreamNodes = new HashSet<>();
        Queue<SootMethod> queue = new LinkedList<>();

        queue.add(sourceContainer);
        allUpstreamNodes.add(sourceContainer);

        while (!queue.isEmpty()) {
            SootMethod current = queue.poll();
            Iterator<Edge> edges = cg.edgesInto(current);
            while (edges.hasNext()) {
                Edge edge = edges.next();
                SootMethod caller = edge.src();
                if (isValidAncestorMethod(caller)) {
                    childToParentEdgesMap.computeIfAbsent(current, k -> new HashSet<>()).add(edge);
                    if (allUpstreamNodes.add(caller)) {
                        queue.add(caller);
                    }
                }
            }
        }


        Map<SootMethod, List<List<Edge>>> sourcePathCache = new HashMap<>();
        Map<SootMethod, Set<SootMethod>> processedAncestors = new HashMap<>();

        for (SootMethod ancestor : allUpstreamNodes) {
            for (Map.Entry<SootMethod, Map<SootMethod, List<List<Edge>>>> entry : sinkToAncestorMultiPathsMap.entrySet()) {
                SootMethod sinkContainer = entry.getKey();
                Map<SootMethod, List<List<Edge>>> cachedPathsToSink = entry.getValue();
                if (cachedPathsToSink.containsKey(ancestor)) {
                    List<List<Edge>> allPathsToSink = cachedPathsToSink.get(ancestor);

                    List<List<Edge>> allPathsToSource = sourcePathCache.computeIfAbsent(
                            ancestor,
                            k -> reconstructAllUpwardPaths(sourceContainer, k, childToParentEdgesMap)
                    );

                    if (!allPathsToSource.isEmpty() && !allPathsToSink.isEmpty()) {
                        Set<Edge> graphForSink = finalSinkGraphs.computeIfAbsent(sinkContainer, k -> new HashSet<>());
                        for (List<Edge> pathToSource : allPathsToSource) {
                            graphForSink.addAll(pathToSource);
                        }
                        for (List<Edge> pathToSink : allPathsToSink) {
                            graphForSink.addAll(pathToSink);
                        }
                    }
                }
            }
        }
    }

    private Map<SootMethod, Map<SootMethod, List<List<Edge>>>> computeSinkAncestorMultiPaths(
            Set<SootMethod> sinkContainers,
            CallGraph cg
    ) {
        Map<SootMethod, Map<SootMethod, List<List<Edge>>>> allSinkPaths = new HashMap<>();
        // Hard bounds so path enumeration cannot explode on dense callgraphs.
        final int MAX_BFS_DEPTH = 10;
        final int MAX_EDGE_PER_NODE = 10;
        final long deadline = System.currentTimeMillis() + 30 * 60 * 1000L;

        for (SootMethod sinkContainer : sinkContainers) {
            if (System.currentTimeMillis() > deadline) {
                System.out.println("Path enumeration budget exhausted; using partial results.");
                break;
            }
            Map<SootMethod, Set<Edge>> childToParentEdgesMap = new HashMap<>();
            Set<SootMethod> allUpstreamNodes = new HashSet<>();
            Queue<SootMethod> queue = new LinkedList<>();

            Map<SootMethod, Integer> depthMap = new HashMap<>();

            queue.add(sinkContainer);
            allUpstreamNodes.add(sinkContainer);
            depthMap.put(sinkContainer, 0);

            while (!queue.isEmpty()) {
                if (System.currentTimeMillis() > deadline) {
                    break;
                }
                SootMethod current = queue.poll();
                int currentDepth = depthMap.get(current);

                if (currentDepth >= MAX_BFS_DEPTH) {
                    continue;
                }

                Iterator<Edge> edges = cg.edgesInto(current);
                int edgeNum = 0;
                while (edges.hasNext()) {
                    edgeNum++;
                    if(edgeNum > MAX_EDGE_PER_NODE){
                        break;
                    }

                    Edge edge = edges.next();
                    SootMethod caller = edge.src();
                    if (isValidAncestorMethod(caller)) {
                        childToParentEdgesMap.computeIfAbsent(current, k -> new HashSet<>()).add(edge);
                        if (allUpstreamNodes.add(caller)) {
                            depthMap.put(caller, currentDepth + 1);
                            queue.add(caller);
                        }
                    }
                }
            }

            Map<SootMethod, List<List<Edge>>> ancestorPathsForOneSink = new HashMap<>();
            for(SootMethod ancestor : allUpstreamNodes){
                if (System.currentTimeMillis() > deadline) {
                    break;
                }
                ancestorPathsForOneSink.put(ancestor,
                        reconstructAllUpwardPaths(sinkContainer, ancestor, childToParentEdgesMap, deadline));
            }
            allSinkPaths.put(sinkContainer, ancestorPathsForOneSink);
        }
        return allSinkPaths;
    }

    private List<List<Edge>> reconstructAllUpwardPaths(
            SootMethod startNode,
            SootMethod endNode,
            Map<SootMethod, Set<Edge>> childToParentEdgesMap
    ) {
        return reconstructAllUpwardPaths(startNode, endNode, childToParentEdgesMap, Long.MAX_VALUE);
    }

    private List<List<Edge>> reconstructAllUpwardPaths(
            SootMethod startNode,
            SootMethod endNode,
            Map<SootMethod, Set<Edge>> childToParentEdgesMap,
            long deadline
    ) {
        List<List<Edge>> allPaths = new ArrayList<>();
        if (startNode.equals(endNode)) {
            allPaths.add(Collections.emptyList());
            return allPaths;
        }
        final int MAX_PATHS_LIMIT = 50;
        final int MAX_EXPANSIONS = 20000;
        int[] budget = {MAX_EXPANSIONS};
        findAllPathsRecursive(
                endNode, startNode, childToParentEdgesMap,
                new LinkedList<>(), allPaths, new HashSet<>(), MAX_PATHS_LIMIT,
                budget, deadline
        );
        return allPaths;
    }

    private void findAllPathsRecursive(
            SootMethod goalNode,
            SootMethod currentNode,
            Map<SootMethod, Set<Edge>> childToParentEdgesMap,
            LinkedList<Edge> currentPath,
            List<List<Edge>> allPaths,
            Set<SootMethod> pathStack,
            int limit,
            int[] budget,
            long deadline
    ) {
        if (allPaths.size() >= limit || budget[0] <= 0
                || System.currentTimeMillis() > deadline) {
            return;
        }
        budget[0]--;

        if (pathStack.contains(currentNode)) {
            return;
        }

        if (currentNode.equals(goalNode)) {
            allPaths.add(new ArrayList<>(currentPath));
            //System.out.println(currentNode);
            return;
        }

        Set<Edge> parentEdges = childToParentEdgesMap.get(currentNode);
        if (parentEdges == null) return;

        pathStack.add(currentNode);

        for (Edge edge : parentEdges) {
            currentPath.addFirst(edge);
            findAllPathsRecursive(
                    goalNode, edge.src(), childToParentEdgesMap,
                    currentPath, allPaths, pathStack, limit, budget, deadline
            );

            currentPath.removeFirst();
        }

        pathStack.remove(currentNode);
    }


    public Map<SootMethod, Set<Edge>> linkOtherSinks(
            Map<SootMethod, Set<Edge>> existingGraphs,
            Set<SootMethod> otherSinkContainers
    ) {
        int MAX_DEPTH = 3;

        Set<SootMethod> nodesInExistingGraphs = new HashSet<>();
        for (Set<Edge> edgeSet : existingGraphs.values()) {
            for (Edge edge : edgeSet) {
                nodesInExistingGraphs.add(edge.src());
                nodesInExistingGraphs.add(edge.tgt());
            }
        }

        if (nodesInExistingGraphs.isEmpty()) {
            return existingGraphs;
        }

        CallGraph cg = Scene.v().getCallGraph();

        for (SootMethod otherSink : otherSinkContainers) {
            Queue<SootMethod> queue = new LinkedList<>();

            Map<SootMethod, Edge> parentEdgeMap = new HashMap<>();

            Set<SootMethod> visited = new HashSet<>();

            Map<SootMethod, Integer> depthMap = new HashMap<>();

            queue.add(otherSink);
            visited.add(otherSink);
            depthMap.put(otherSink, 1);

            boolean connectionFound = false;

            while (!queue.isEmpty() && !connectionFound) {
                SootMethod current = queue.poll();
                int currentDepth = depthMap.get(current);

                if (nodesInExistingGraphs.contains(current)) {
                    LinkedList<Edge> connectingPath = new LinkedList<>();
                    SootMethod step = current;
                    while (parentEdgeMap.containsKey(step)) {
                        Edge edge = parentEdgeMap.get(step);
                        connectingPath.addFirst(edge);
                        step = edge.src();
                    }

                    for (Set<Edge> graphEdges : existingGraphs.values()) {
                        if (graphEdges.stream().anyMatch(e -> e.src().equals(current) || e.tgt().equals(current))) {
                            graphEdges.addAll(connectingPath);
                            break;
                        }
                    }

                    connectionFound = true;
                }

                if (currentDepth >= MAX_DEPTH) {
                    continue;
                }

                Iterator<Edge> edges = cg.edgesInto(current);
                while (edges.hasNext()) {
                    Edge edge = edges.next();
                    SootMethod caller = edge.src();
                    if (visited.add(caller)) {
                        queue.add(caller);
                        depthMap.put(caller, currentDepth + 1);
                        parentEdgeMap.put(current, edge);
                    }
                }
            }
        }
        return existingGraphs;
    }



}
