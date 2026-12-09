package org.fingraph.PatchGraph;

import org.fingraph.graph.PartialProgramGraph;
import soot.Scene;
import soot.SootClass;
import soot.SootMethod;
import soot.jimple.toolkits.callgraph.CallGraph;
import soot.jimple.toolkits.callgraph.Edge;

import java.util.*;

import static org.fingraph.PatchGraph.GraphUtil.*;

public class PatchPartialProgramGraph {

    private Set<PartialProgramGraph> partialProgramGraphs;
    private Set<CallChainGen.CallChain> callChainsJavaGet;
    private Set<CallChainGen.CallChain> callChainsJavaTrans;
    private Set<CallChainGen.CallChain> callChainsJavaThread;

    public PatchPartialProgramGraph(
            Set<PartialProgramGraph> partialProgramGraphs,
            Set<CallChainGen.CallChain> callChainsJavaGet,
            Set<CallChainGen.CallChain> callChainsJavaTrans,
            Set<CallChainGen.CallChain> callChainsJavaThread
    ) {
        this.partialProgramGraphs = partialProgramGraphs;
        this.callChainsJavaGet = callChainsJavaGet;
        this.callChainsJavaTrans = callChainsJavaTrans;
        this.callChainsJavaThread = callChainsJavaThread;
    }

    private static final Set<String> IGNORED_METHOD_SIGNATURES = new HashSet<>(Arrays.asList(
            "<java.lang.reflect.Method: java.lang.Object invoke(java.lang.Object,java.lang.Object[])>",
            "<java.lang.reflect.Constructor: java.lang.Object newInstance(java.lang.Object[])>",
            "<sun.reflect.DelegatingMethodAccessorImpl: java.lang.Object invoke(java.lang.Object,java.lang.Object[])>",
            "<sun.reflect.NativeMethodAccessorImpl: java.lang.Object invoke(java.lang.Object,java.lang.Object[])>",
            "<java.lang.Thread: void run()>",
            "<java.util.concurrent.Executors$RunnableAdapter: java.lang.Object call()>",
            "<java.util.concurrent.FutureTask: void run()>",
            "<android.os.Handler: void handleMessage(android.os.Message)>",
            "<android.os.Looper: void loop()>"
    ));

    public Set<PartialProgramGraph> getPartialProgramGraphs(){
        return partialProgramGraphs;
    }

    public void patchCallChain() {
        // When FlowDroid times out before the callgraph exists, keep going:
        // the dynamic graphs can still be built from the collected call chains.
        CallGraph cg;
        try {
            cg = Scene.v().getCallGraph();
        } catch (RuntimeException e) {
            System.err.println("No call graph available, skipping thread-chain merging: " + e.getMessage());
            cg = null;
        }

        patchCallChainSet(callChainsJavaGet, cg);
        patchCallChainSet(callChainsJavaTrans, cg);
    }

    public void patchCallChainSet(Set<CallChainGen.CallChain> chainsToPatch, CallGraph cg) {
        for (CallChainGen.CallChain chain : chainsToPatch) {
            List<CallChainGen.CallChainNode> stack = chain.getStack();
            if (stack.size() < 2) {
                continue;
            }

            CallChainGen.CallChainNode lastNode = stack.get(stack.size() - 1);
            SootMethod lastMethod = lastNode.getMethod();
            if (!lastMethod.getSignature().equals("<java.lang.Thread: void run()>")) {
                continue;
            }

            CallChainGen.CallChainNode userRunNode = stack.get(stack.size() - 2);
            SootMethod userRunMethod = userRunNode.getMethod();

            for (CallChainGen.CallChain threadChain : (cg == null
                    ? Collections.<CallChainGen.CallChain>emptySet()
                    : callChainsJavaThread)) {
                List<CallChainGen.CallChainNode> threadStack = threadChain.getStack();
                if (threadStack.size() < 2) {
                    continue;
                }

                CallChainGen.CallChainNode runNode = threadStack.get(1);
                SootMethod runMethod = runNode.getMethod();

                boolean matched = false;
                Iterator<Edge> edges = cg.edgesInto(userRunMethod);
                while (edges.hasNext()) {
                    Edge edge = edges.next();
                    if (edge.src().getSignature().equals(runMethod.getSignature())) {
                        matched = true;
                        break;
                    }
                }
                if(!matched && stack.size() >= 3){
                    CallChainGen.CallChainNode userRunNodeLambda = stack.get(stack.size() - 3);
                    SootMethod userRunMethodLambda = userRunNodeLambda.getMethod();
                    Iterator<Edge> edgesLambda = cg.edgesInto(userRunMethodLambda);

                    while (edgesLambda.hasNext()) {
                        Edge edge = edgesLambda.next();
                        if (edge.src().getSignature().equals(runMethod.getSignature())) {
                            matched = true;
                            break;
                        }
                    }
                }
                if (!matched) {
                    continue;
                }

                stack.remove(stack.size() - 1);
                for (int i = 1; i < threadStack.size(); i++) {
                    stack.add(threadStack.get(i));
                }

                break;
            }
        }
    }


    public void patchGraph(){
        Set<CallChainGen.CallChain> deleteCallChainTrans = new HashSet<>();

        for(CallChainGen.CallChain callChain : callChainsJavaTrans){
            SootMethod callChainSink =  extractCallChainSink(callChain);
            for(PartialProgramGraph partialProgramGraph : partialProgramGraphs){
                SootMethod sink = partialProgramGraph.getSink();
                if(callChainSink == sink){
                    deleteCallChainTrans.add(callChain);
                    break;
                }
            }
        }
        callChainsJavaTrans.removeAll(deleteCallChainTrans);

        Map<SootMethod, List<CallChainGen.CallChain>> transIndex = new HashMap<>();
        for(CallChainGen.CallChain trans : callChainsJavaTrans){
            for(CallChainGen.CallChainNode node : trans.getStack()){
                transIndex
                        .computeIfAbsent(node.getMethod(), k->new ArrayList<>())
                        .add(trans);
            }
        }
        Map<SootMethod, List<PartialProgramGraph>> graphIndex = new HashMap<>();
        for(PartialProgramGraph g : partialProgramGraphs) {
            for(SootMethod m : g.getAllMethods()) {
                graphIndex.computeIfAbsent(m, k->new ArrayList<>()).add(g);
            }
        }

        Set<CallChainGen.CallChain> deleteCallChainGet = new HashSet<>();
        for(CallChainGen.CallChain callChainGet : callChainsJavaGet) {
            for(CallChainGen.CallChainNode gn : callChainGet.getStack()) {
                SootMethod meetMethod = gn.getMethod();
                if(graphIndex.containsKey(meetMethod)) {
                    for (PartialProgramGraph graph : graphIndex.get(meetMethod)) {
                        extendExistingPPG(graph, callChainGet, null, meetMethod, null);
                    }
                    deleteCallChainGet.add(callChainGet);
                    break;
                }
            }
        }
        callChainsJavaGet.removeAll(deleteCallChainGet);

        Map<CallChainGen.CallChain, PartialProgramGraph> newPPGs = new HashMap<>();
        for(CallChainGen.CallChain callChainGet : callChainsJavaGet) {
            for(CallChainGen.CallChainNode gn : callChainGet.getStack()) {
                SootMethod meetMethod = gn.getMethod();
                if(GraphUtil.isSystemMethod(meetMethod)){
                    continue;
                }
                if(transIndex.containsKey(meetMethod)){
                    for (CallChainGen.CallChain callChainTrans : transIndex.get(meetMethod)) {
                        if(newPPGs.containsKey(callChainTrans)) {
                            extendExistingPPG(
                                    newPPGs.get(callChainTrans),
                                    callChainGet,
                                    callChainTrans,
                                    meetMethod,
                                    null
                            );
                        } else {
                            PartialProgramGraph newPPG = createNewPPG(
                                    callChainGet, callChainTrans, meetMethod, null
                            );
                            newPPGs.put(callChainTrans, newPPG);
                        }
                    }
                    break;
                } else if (isLifecycleMethod(meetMethod)) {
                    SootClass declaringClass = meetMethod.getDeclaringClass();
                    for (SootMethod otherMethod : declaringClass.getMethods()) {
                        if (!otherMethod.equals(meetMethod) && isLifecycleMethod(otherMethod)) {
                            if (transIndex.containsKey(otherMethod)) {
                                for (CallChainGen.CallChain callChainTrans : transIndex.get(otherMethod)) {
                                    if (newPPGs.containsKey(callChainTrans)) {
                                        extendExistingPPG(
                                                newPPGs.get(callChainTrans),
                                                callChainGet,
                                                callChainTrans,
                                                meetMethod,
                                                otherMethod
                                        );
                                    } else {
                                        PartialProgramGraph newPPG = createNewPPG(
                                                callChainGet, callChainTrans, meetMethod, otherMethod
                                        );
                                        newPPGs.put(callChainTrans, newPPG);
                                    }
                                }
                                break;
                            }
                        }
                    }
                }
            }
        }

        partialProgramGraphs.addAll(newPPGs.values());

    }


    private SootMethod extractCallChainSink(CallChainGen.CallChain callChain){
        List<CallChainGen.CallChainNode> stack = callChain.getStack();
        for (CallChainGen.CallChainNode node : stack.subList(1, stack.size())) {
            SootMethod method = node.getMethod();
            if (method == null) {
                continue;
            }

            if (method.isNative()) {
                continue;
            }

            String signature = method.getSignature();
            if (IGNORED_METHOD_SIGNATURES.contains(signature)) continue;

            return method;
        }
        return null;
    }

    private void extendExistingPPG(
            PartialProgramGraph graph,
            CallChainGen.CallChain callChainGet,
            CallChainGen.CallChain callChainTrans,
            SootMethod meetMethod,
            SootMethod lifecycleMethod
    ) {
        List<CallChainGen.CallChainNode> stack = callChainGet.getStack();
        SootMethod prev = null;
        for(CallChainGen.CallChainNode node : stack) {
            SootMethod curr = node.getMethod();

            if(isSystemMethod(curr) || isReflectMethod(curr)){
                continue;
            }

            graph.addMethod(curr);

            if(prev != null) {
                graph.addDummyEdge(prev, curr);
            } else {
                //graph.addInitialNodes(curr);
                String signature = callChainGet.getTarget_class() + ": " + callChainGet.getTarget_method();
                graph.addInitialNodes(curr, signature);
            }

            if(curr.equals(meetMethod)) {
                if(lifecycleMethod == null) {
                    break;
                } else {
                    SootMethod dummyMain = getDummyMain(meetMethod, lifecycleMethod);
                    
                    if(dummyMain != null) {
                        graph.addMethod(dummyMain);
                        graph.addDummyEdge(dummyMain, meetMethod);
                        graph.addDummyEdge(dummyMain, lifecycleMethod);
                    }
                }
            }
            prev = curr;
        }

        if(!graph.methodInCallGraph(meetMethod) && callChainTrans != null){
            prev = null;
            for(CallChainGen.CallChainNode node : callChainTrans.getStack()){
                SootMethod curr = node.getMethod();
                if(isSystemMethod(curr) || isReflectMethod(curr)){
                    continue;
                }
                if(graph.methodInCallGraph(curr)){
                    prev = curr;
                    continue;
                }
                graph.addMethod(curr);
                if(prev != null) {
                    graph.addDummyEdge(prev, curr);
                }
                if(curr.equals(meetMethod)) {
                    if(lifecycleMethod == null) {
                        break;
                    } else {
                        SootMethod dummyMain = getDummyMain(meetMethod, lifecycleMethod);
                        if(dummyMain != null) {
                            graph.addMethod(dummyMain);
                            graph.addDummyEdge(dummyMain, meetMethod);
                            graph.addDummyEdge(dummyMain, lifecycleMethod);
                        }
                    }
                }
                prev = curr;
            }
        }

    }


    private PartialProgramGraph createNewPPG(
            CallChainGen.CallChain callChainGet,
            CallChainGen.CallChain callChainTrans,
            SootMethod meetMethod,
            SootMethod lifecycleMethod
    ) {
        SootMethod sinkMethod = extractCallChainSink(callChainTrans);
        PartialProgramGraph graph = new PartialProgramGraph(sinkMethod);

        List<CallChainGen.CallChainNode> getStack = callChainGet.getStack();
        SootMethod prev = null;
        for(CallChainGen.CallChainNode node : getStack) {
            SootMethod curr = node.getMethod();

            if(isSystemMethod(curr) || isReflectMethod(curr)){
                continue;
            }

            graph.addMethod(curr);
            if(prev != null) {
                graph.addDummyEdge(prev, curr);
            } else {
                //graph.addInitialNodes(curr);
                String signature = callChainGet.getTarget_class() + ": " + callChainGet.getTarget_method();
                graph.addInitialNodes(curr, signature);
            }
            if(curr.equals(meetMethod)) {
                break;
            }
            prev = curr;
        }

        List<CallChainGen.CallChainNode> transStack = new ArrayList<>(callChainTrans.getStack());
        prev = null;
        for(CallChainGen.CallChainNode node : transStack) {
            SootMethod curr = node.getMethod();

            if(isSystemMethod(curr) || isReflectMethod(curr)){
                continue;
            }

            graph.addMethod(curr);
            if(prev != null) {
                graph.addDummyEdge(prev, curr);
            }
            if(curr.equals(meetMethod)) {
                break;
            } else if (lifecycleMethod != null && curr == lifecycleMethod) {
                SootMethod dummyMain = getDummyMain(meetMethod, lifecycleMethod);
                if(dummyMain != null) {
                    graph.addMethod(dummyMain);
                    graph.addDummyEdge(dummyMain, meetMethod);
                    graph.addDummyEdge(dummyMain, lifecycleMethod);
                    break;
                }
            }
            prev = curr;
        }

        String sinkSignature = callChainTrans.getTarget_class() + ": " + callChainTrans.getTarget_method();
        //graph.setEndNode(sinkMethod, sinkSignature);
        graph.addEndNodes(sinkMethod, sinkSignature);

        return graph;
    }

    private SootMethod getDummyMain(SootMethod method1, SootMethod method2){
        CallGraph cg;
        try {
            cg = Scene.v().getCallGraph();
        } catch (RuntimeException e) {
            return null;
        }
        Iterator<Edge> edgesFromM1 = cg.edgesInto(method1);
        while (edgesFromM1.hasNext()) {
            Edge edgeFromM1 = edgesFromM1.next();
            SootMethod src = edgeFromM1.src();
            Iterator<Edge> edgesFromM2 = cg.edgesInto(method2);
            while (edgesFromM2.hasNext()){
                Edge edgeFromM2 = edgesFromM2.next();
                if(edgeFromM2.src().equals(src)){
                    return src;
                }
            }
        }
        return null;
    }
}
