package org.fingraph.graph;

import soot.Unit;

public class DataFlowEdge {
    private Unit src;
    private Unit tgt;

    public void setSrc(Unit src){
        this.src = src;
    }

    public void setTgt(Unit tgt){
        this.tgt = tgt;
    }

    public Unit getSrc(){
        return src;
    }

    public Unit getTgt(){
        return tgt;
    }
}
