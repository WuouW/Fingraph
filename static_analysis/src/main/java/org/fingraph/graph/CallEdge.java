package org.fingraph.graph;

import java.util.Objects;

public class CallEdge {
    private FunctionNode src;
    private FunctionNode tgt;

    public void setSrc(FunctionNode src){
        this.src = src;
    }

    public void setTgt(FunctionNode tgt){
        this.tgt = tgt;
    }

    public FunctionNode getSrc(){
        return src;
    }

    public FunctionNode getTgt(){
        return tgt;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof CallEdge)) return false;
        CallEdge callEdge = (CallEdge) o;
        return Objects.equals(src.getSootMethod().getSignature(), callEdge.src.getSootMethod().getSignature()) &&
                Objects.equals(tgt.getSootMethod().getSignature(), callEdge.tgt.getSootMethod().getSignature());
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                src.getSootMethod().getSignature(),
                tgt.getSootMethod().getSignature()
        );
    }
}
