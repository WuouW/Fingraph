package org.fingraph.graph;

import soot.SootMethod;
import soot.jimple.Stmt;
import soot.toolkits.graph.BriefUnitGraph;
import soot.toolkits.graph.UnitGraph;

import java.util.HashSet;
import java.util.Set;

public class FunctionNode {
    private final SootMethod sootMethod;
    private final UnitGraph cfg;
    private Set<DataFlowEdge> dataFlowEdges = new HashSet<>();

    public FunctionNode(SootMethod sootMethod){
        this.sootMethod = sootMethod;
        if(sootMethod.hasActiveBody()) {
            this.cfg = new BriefUnitGraph(sootMethod.getActiveBody());
        } else {
            this.cfg = null;
        }
    }

    public void addDataFlowEdge(Stmt src, Stmt tgt){
        for(DataFlowEdge edge : dataFlowEdges){
            Stmt tmpSrc = (Stmt) edge.getSrc();
            Stmt tmpTgt = (Stmt) edge.getTgt();
            if(tmpSrc == src && tmpTgt == tgt){
                return;
            }
        }
        DataFlowEdge dataFlowEdge = new DataFlowEdge();
        dataFlowEdge.setSrc(src);
        dataFlowEdge.setTgt(tgt);
        dataFlowEdges.add(dataFlowEdge);
    }

    public SootMethod getSootMethod(){
        return sootMethod;
    }

    public Set<DataFlowEdge> getDataFlowEdges(){
        return dataFlowEdges;
    }

    public UnitGraph getUnitGraph(){
        return cfg;
    }

    @Override
    public String toString() {
        return sootMethod.toString();
    }
}
