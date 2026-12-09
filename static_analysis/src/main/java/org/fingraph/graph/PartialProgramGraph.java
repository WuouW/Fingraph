package org.fingraph.graph;

import soot.Scene;
import soot.SootMethod;
import soot.jimple.Stmt;
import soot.jimple.toolkits.callgraph.CallGraph;
import soot.jimple.toolkits.callgraph.Edge;

import java.util.*;

public class PartialProgramGraph {
    private final SootMethod sink;
    private Set<SootMethod> sootMethods = new HashSet<>();
    private Set<FunctionNode> nodes = new HashSet<>();
    private Set<CallEdge> edges = new HashSet<>();
    //private Set<FunctionNode> initialNodes = new HashSet<>();
    private Map<FunctionNode, Set<String>> initialNodes = new HashMap<>();
    private Map<FunctionNode, Set<String>> endNodes = new HashMap<>();
    private String sinkSignature;

    private CallGraph fullCG;

    public PartialProgramGraph(SootMethod sink){
        this.sink = sink;
        fullCG = Scene.v().getCallGraph();
    }

    public void addMethod(SootMethod method){
        if(sootMethods.contains(method)){
            return;
        }
        sootMethods.add(method);
        FunctionNode functionNode = new FunctionNode(method);
        nodes.add(functionNode);
    }

    public void addEdge(SootMethod method1, SootMethod method2){
        FunctionNode src = null;
        FunctionNode tgt = null;

        if(method1 == null || method2 == null)
            return;

        Iterator<Edge> edges1 = fullCG.edgesOutOf(method1);
        while (edges1.hasNext()) {
            Edge edge = edges1.next();
            if (edge.tgt().equals(method2)) {
                src = findFunctionNode(method1);
                tgt = findFunctionNode(method2);
            }
        }
        Iterator<Edge> edges2 = fullCG.edgesOutOf(method2);
        while (edges2.hasNext()) {
            Edge edge = edges2.next();
            if (edge.tgt().equals(method1)) {
                src = findFunctionNode(method2);
                tgt = findFunctionNode(method1);
            }
        }

        if(src == null || tgt == null){
            return;
        }
        CallEdge callEdge = new CallEdge();
        callEdge.setSrc(src);
        callEdge.setTgt(tgt);
        edges.add(callEdge);
    }

    public void addDummyEdge(SootMethod method1, SootMethod method2){
        FunctionNode src = null;
        FunctionNode tgt = null;

        if(method1 == null || method2 == null)
            return;

        src = findFunctionNode(method2);
        tgt = findFunctionNode(method1);

        if(src == null || tgt == null){
            return;
        }
        CallEdge callEdge = new CallEdge();
        callEdge.setSrc(src);
        callEdge.setTgt(tgt);
        edges.add(callEdge);
    }

    public void addDfgEdge(Stmt src, Stmt tgt, SootMethod method){
        if(src == null || tgt == null){
            return;
        }
        FunctionNode node = findFunctionNode(method);
        if(node != null) {
            node.addDataFlowEdge(src, tgt);
        }
    }

    public void addInitialNodes(SootMethod method, String signature){
        FunctionNode node = findFunctionNode(method);
        //initialNodes.add(node);

        if (node == null) {
            return;
        }
        signature = signature.replace("<", "").replace(">", "");
        initialNodes.computeIfAbsent(node, k -> new HashSet<>()).add(signature);
    }

    public void addEndNodes(SootMethod method, String signature){
        FunctionNode node = findFunctionNode(method);

        if (node == null) {
            return;
        }
        signature = signature.replace("<", "").replace(">", "");
        endNodes.computeIfAbsent(node, k -> new HashSet<>()).add(signature);
    }

    public Set<String> getSourceSignature(FunctionNode node){
        return initialNodes.getOrDefault(node, null);
    }

    public Set<String> getSinkSignature(FunctionNode node){
        return endNodes.getOrDefault(node, null);
    }

//    public void setEndNode(SootMethod method, String signature){
//        endNode = findFunctionNode(method);
//        sinkSignature = signature.replace("<", "").replace(">", "");
//    }

    public FunctionNode findFunctionNode(SootMethod method){
        for(FunctionNode node : nodes){
            SootMethod tmp = node.getSootMethod();
            if(method == tmp){
                return node;
            }
        }
        return null;
    }

    public boolean methodInCallGraph(SootMethod method){
        return sootMethods.contains(method);
    }

    public boolean containsEdge(SootMethod src, SootMethod tgt){
        for(CallEdge edge: edges){
            if (Objects.equals(src.getSignature(), edge.getSrc().getSootMethod().getSignature()) &&
                    Objects.equals(tgt.getSignature(), edge.getTgt().getSootMethod().getSignature())
            ) {
                return true;
            }
        }
        return false;
    }

    public Set<FunctionNode> getCallerOfMethod(FunctionNode fn){
        Set<FunctionNode> caller = new HashSet<>();
        for(CallEdge edge : edges){
            if(edge.getTgt() == fn){
                caller.add(edge.getSrc());
            }
        }
        return caller;
    }

    public Set<FunctionNode> getCalleeOfMethod(FunctionNode fn){
        Set<FunctionNode> callee = new HashSet<>();
        for(CallEdge edge : edges){
            if(edge.getSrc() == fn){
                callee.add(edge.getTgt());
            }
        }
        return callee;
    }

    public SootMethod getSink(){
        //return sink;
        return sink;
    }

    public Set<SootMethod> getAllMethods(){
        return sootMethods;
    }

    public Set<FunctionNode> getInitialNodes() {
        //return initialNodes;
        return initialNodes.keySet();
    }

    public Set<FunctionNode> getEndNodes() {
        //return initialNodes;
        return endNodes.keySet();
    }

//    public FunctionNode getEndNode(){
//        return endNode;
//    }

    public Set<CallEdge> getEdges() {
        return edges;
    }

    @Override
    public String toString(){
        StringBuilder sb = new StringBuilder();
        for(CallEdge edge : edges){
            FunctionNode srcNode = edge.getSrc();
            FunctionNode tgtNode = edge.getTgt();
            if(srcNode != null && tgtNode != null) {
                sb.append(srcNode)
                        .append(" -> ")
                        .append(tgtNode)
                        .append("\n");
            }
        }
        return sb.toString();
    }
}
