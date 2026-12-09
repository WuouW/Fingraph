package org.fingraph;

import org.fingraph.PatchGraph.CallChainGen;
import org.fingraph.PatchGraph.PatchPartialProgramGraph;
import org.fingraph.graph.PartialProgramGraph;
import soot.SootField;
import soot.SootMethod;
import soot.Value;
import soot.jimple.AssignStmt;
import soot.jimple.FieldRef;
import soot.jimple.InvokeExpr;
import soot.jimple.Stmt;
import soot.jimple.infoflow.android.SetupApplication;
import soot.jimple.infoflow.handlers.ResultsAvailableHandler;
import soot.jimple.infoflow.results.InfoflowResults;
import soot.jimple.infoflow.results.ResultSinkInfo;
import soot.jimple.infoflow.results.ResultSourceInfo;
import soot.jimple.infoflow.solver.cfg.IInfoflowCFG;
import soot.jimple.infoflow.sourcesSinks.definitions.ISourceSinkDefinition;

import soot.jimple.toolkits.callgraph.Edge;

import java.util.*;

import java.io.IOException;

import org.fingraph.BasicGraphGen.SourceSinkFindResult;

public class ResultsGraphGen implements ResultsAvailableHandler {
    private IInfoflowCFG cfg;
    private InfoflowResults results;
    private FileSourceFilter sourceFilter;
    private Set<PartialProgramGraph> graphs = new HashSet<>();
    private Set<PartialProgramGraph> staticGraphs = new HashSet<>();
    private Set<PartialProgramGraph> dynamicGraphs = new HashSet<>();
    private boolean sign = false;
    private final String apkDirPath;

    public ResultsGraphGen(String apkDirPath) {
        this.apkDirPath = apkDirPath;
    }

    @Override
    public void onResultsAvailable(IInfoflowCFG cfg, InfoflowResults results) {
        this.cfg = cfg;
        this.results = results;
        this.sourceFilter = new FileSourceFilter(cfg);
        this.sign = true;

        if (results != null && results.getResults() != null){
            for (ResultSinkInfo sink : results.getResults().keySet()){
                PartialProgramGraph partialProgramGraph = new PartialProgramGraph(
                        cfg.getMethodOf(sink.getStmt())
                );
                for(ResultSourceInfo source : results.getResults().get(sink)){
                    // File-read / command-exec sources are only kept when the
                    // recovered filename / command line points at device
                    // fingerprint information; ordinary app I/O is dropped.
                    FileSourceFilter.SourceKind kind = sourceFilter.sourceKind(source);
                    if (kind != FileSourceFilter.SourceKind.OTHER
                            && !sourceFilter.isFingerprintSource(source, kind)) {
                        continue;
                    }
                    constructGraph(partialProgramGraph, source);
                }
                Stmt sinkStmt = sink.getStmt();
                partialProgramGraph.addEndNodes(cfg.getMethodOf(sinkStmt), getSignatureFromStmt(sinkStmt));
                graphs.add(partialProgramGraph);
            }
        }

        handleDynamicAnalysisResult();

        // debug
        //System.out.println(graphs);
    }

    private void constructGraph(PartialProgramGraph partialProgramGraph, ResultSourceInfo source){
        SootMethod tmpMethod = null;
        Stmt tmpStmt = null;
        Stmt sourceStmt = source.getStmt();
        if(source.getPath() != null){
            for(Stmt stmt : source.getPath()){
                SootMethod sootMethod = cfg.getMethodOf(stmt);

                if (!partialProgramGraph.methodInCallGraph(sootMethod)) {
                    partialProgramGraph.addMethod(sootMethod);
                }
                if (tmpMethod != null &&
                        !partialProgramGraph.containsEdge(tmpMethod, sootMethod) &&
                        !Objects.equals(tmpMethod.getSignature(), sootMethod.getSignature())
                ) {
                    partialProgramGraph.addEdge(tmpMethod, sootMethod);
                }
                if (tmpStmt != null) {
                    partialProgramGraph.addDfgEdge(tmpStmt, stmt, sootMethod);
                }
                if(tmpMethod == null && tmpStmt == null){
                    String signature = getSignatureFromStmt(sourceStmt);
                    //partialProgramGraph.addInitialNodes(sootMethod);
                    partialProgramGraph.addInitialNodes(sootMethod, signature);
                }

                tmpMethod = sootMethod;
                tmpStmt = stmt;
            }
        }
    }

    public String getSignatureFromStmt(Stmt stmt) {
        if (stmt == null) {
            return "null_stmt";
        }

        if (stmt.containsInvokeExpr()) {
            InvokeExpr invokeExpr = stmt.getInvokeExpr();
            SootMethod method = invokeExpr.getMethod();
            return method.getSignature();
        }

        if (stmt instanceof AssignStmt assignStmt) {
            Value rightOp = assignStmt.getRightOp();
            if (rightOp instanceof FieldRef fieldRef) {
                SootField field = fieldRef.getField();
                return field.getSignature();
            }
        }

        return stmt.toString();
    }

    public void constructGraphStatic(SetupApplication app){
        Collection<? extends ISourceSinkDefinition> sources = app.getSources();
        Collection<? extends ISourceSinkDefinition> sinks = app.getSinks();

        BasicGraphGen basicGraphGen = new BasicGraphGen();
        SourceSinkFindResult ssfr = basicGraphGen.findSourcesAndSinks(sources, sinks);
        // Drop file/command source definitions whose constants are not
        // fingerprint-related before any graph is built.
        FileSourceFilter.filterStaticSources(ssfr);
        Set<SootMethod> otherSinkContainers = new HashSet<>();
        Map<SootMethod, Set<Edge>> graph = basicGraphGen.findSinkCentricGraphs(ssfr, otherSinkContainers);
        if(graph.isEmpty()){
            return;
        }

        GraphPruner gp = new GraphPruner(ssfr, graph);
        graph = gp.pruneGraphs(graph);
        graph = basicGraphGen.linkOtherSinks(graph, otherSinkContainers);

        for(Map.Entry<SootMethod, Set<Edge>> entry : graph.entrySet()){
            SootMethod sinkMethod = entry.getKey();
            Set<Edge> edgeGraph = entry.getValue();

            if(edgeGraph == null || edgeGraph.size() == 0){
                continue;
            }

            PartialProgramGraph partialProgramGraph = new PartialProgramGraph(sinkMethod);

            Set<SootMethod> nodesInThisGraph = new HashSet<>();
            for (Edge edge : edgeGraph) {
                SootMethod src = edge.src();
                SootMethod tgt = edge.tgt();

                partialProgramGraph.addMethod(src);
                partialProgramGraph.addMethod(tgt);
                nodesInThisGraph.add(src);
                nodesInThisGraph.add(tgt);

                //partialProgramGraph.addEdge(src, tgt);
                partialProgramGraph.addDummyEdge(tgt, src);
            }

            for (SootMethod node : nodesInThisGraph) {
                if (ssfr.sourceMethods.containsKey(node)) {
                    Set<ISourceSinkDefinition> sourceDefs = ssfr.sourceMethods.get(node);
                    for (ISourceSinkDefinition def : sourceDefs) {
                        partialProgramGraph.addInitialNodes(node, def.toString());
                    }
                }
                if (ssfr.sinkMethods.containsKey(node)) {
                    Set<ISourceSinkDefinition> sinkDefs = ssfr.sinkMethods.get(node);
                    for (ISourceSinkDefinition def : sinkDefs) {
                        partialProgramGraph.addEndNodes(node, def.toString());
                    }
                }
            }

            this.graphs.add(partialProgramGraph);
            this.staticGraphs.add(partialProgramGraph);
        }
    }

    public void handleDynamicAnalysisResult(){
        CallChainGen javaGetCallChainGen = new CallChainGen(
                apkDirPath + "/info_get.json"
        );
        try {
            javaGetCallChainGen.loadCallChainsFromJson();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        Set<CallChainGen.CallChain> javaGetCallChain = javaGetCallChainGen.getAllCallChain();

        CallChainGen javaTransCallChainGen = new CallChainGen(
                apkDirPath + "/info_trans.json"
        );
        try {
            javaTransCallChainGen.loadCallChainsFromJson();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        Set<CallChainGen.CallChain> javaTransCallChain = javaTransCallChainGen.getAllCallChain();

        CallChainGen javaThreadCallChainGen = new CallChainGen(
                apkDirPath + "/thread.json"
        );
        try {
            javaThreadCallChainGen.loadCallChainsFromJson();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        Set<CallChainGen.CallChain> javaThreadCallChain = javaThreadCallChainGen.getAllCallChain();

        PatchPartialProgramGraph pppg = new PatchPartialProgramGraph(
                graphs, javaGetCallChain, javaTransCallChain, javaThreadCallChain
        );
        pppg.patchCallChain();
        pppg.patchGraph();
        graphs = pppg.getPartialProgramGraphs();
    }

    public void constructGraphDynamic(){
        CallChainGen javaGetCallChainGen = new CallChainGen(
                apkDirPath + "/info_get.json"
        );
        try {
            javaGetCallChainGen.loadCallChainsFromJson();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        Set<CallChainGen.CallChain> javaGetCallChain = javaGetCallChainGen.getAllCallChain();

        CallChainGen javaTransCallChainGen = new CallChainGen(
                apkDirPath + "/info_trans.json"
        );
        try {
            javaTransCallChainGen.loadCallChainsFromJson();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        Set<CallChainGen.CallChain> javaTransCallChain = javaTransCallChainGen.getAllCallChain();

        CallChainGen javaThreadCallChainGen = new CallChainGen(
                apkDirPath + "/thread.json"
        );
        try {
            javaThreadCallChainGen.loadCallChainsFromJson();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        Set<CallChainGen.CallChain> javaThreadCallChain = javaThreadCallChainGen.getAllCallChain();

        PatchPartialProgramGraph pppg = new PatchPartialProgramGraph(
                dynamicGraphs, javaGetCallChain, javaTransCallChain, javaThreadCallChain
        );
        pppg.patchCallChain();
        pppg.patchGraph();
        dynamicGraphs = pppg.getPartialProgramGraphs();

        if(graphs.isEmpty()){
            graphs = dynamicGraphs;
        }
    }

    public void constructGraphGeneral(SetupApplication app){
        constructGraphStatic(app);
        handleDynamicAnalysisResult();
        this.sign = true;
    }

    public boolean getSign(){
        return sign;
    }

    public Set<PartialProgramGraph> getGraphs(){
        return graphs;
    }

    public Set<PartialProgramGraph> getStaticGraphs(){
        return staticGraphs;
    }

    public Set<PartialProgramGraph> getDynamicGraphs(){
        return dynamicGraphs;
    }

    

}
