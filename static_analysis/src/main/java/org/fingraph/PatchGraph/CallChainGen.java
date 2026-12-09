package org.fingraph.PatchGraph;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import soot.Scene;
import soot.SootClass;
import soot.SootMethod;

import java.io.File;
import java.io.IOException;
import java.util.*;

import static org.fingraph.PatchGraph.GraphUtil.*;

public class CallChainGen {
    private final String callChainPath;
    private Set<CallChain> allCallChain = new HashSet<>();

    private static final List<String> SYSTEM_PACKAGE_PREFIXES = Arrays.asList(
            "android.",
            "java.",
            "javax.",
            "kotlin.",
            "dalvik.",
            "com.android.",
            "com.google.android.",
            "androidx."
    );

    public CallChainGen(String callChainPath){
        this.callChainPath = callChainPath;
    }

    public class CallChain {
        private String target_class;
        private String target_method;
        private List<CallChainNode> stack;

        public String getTarget_class() {
            return target_class;
        }

        public void setTarget_class(String target_class) {
            this.target_class = target_class;
        }

        public String getTarget_method() {
            return target_method;
        }

        public void setTarget_method(String target_method) {
            this.target_method = target_method;
        }

        public List<CallChainNode> getStack() {
            return stack;
        }

        public void setStack(List<CallChainNode> stack) {
            this.stack = stack;
        }

        @Override
        public String toString() {
            StringBuilder s = new StringBuilder();
            s.append("target class: ").append(target_class).append("\n");
            s.append("target method: ").append(target_method).append("\n");
            for(CallChainNode node : stack){
                s.append(node.toString());
            }
            s.append('\n');
            return s.toString();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o){
                return true;
            }
            if (o == null || getClass() != o.getClass()){
                return false;
            }
            CallChain that = (CallChain) o;
            return Objects.equals(target_class, that.target_class) &&
                    Objects.equals(target_method, that.target_method) &&
                    Objects.equals(stack, that.stack);
        }

        @Override
        public int hashCode() {
            return Objects.hash(target_class, target_method, stack);
        }
    }

    public class CallChainNode {
        private String filename;
        private int line;
        private SootMethod method;

        public void setFilename(String filename){
            this.filename = filename;
        }

        public String getFilename(){
            return filename;
        }

        public void setLine(int line){
            this.line = line;
        }

        public int getLine() {
            return line;
        }

        public void setMethod(SootMethod method){
            this.method = method;
        }

        public SootMethod getMethod() {
            return method;
        }

        @Override
        public String toString() {
            return "      method: " + method.toString() + "\n";
        }

        @Override
        public boolean equals(Object o) {
            if (this == o){
                return true;
            }
            if (o == null || getClass() != o.getClass()){
                return false;
            }
            CallChainNode that = (CallChainNode) o;
            return Objects.equals(this.getMethod().getSignature(), that.getMethod().getSignature());
        }

        @Override
        public int hashCode() {
            return Objects.hash(this.getMethod().getSignature());
        }
    }

    public Set<CallChain> getAllCallChain(){
        return allCallChain;
    }

    private SootMethod resolveSootMethod(String clazzName, String methodName) {
        try {
            SootClass sootClass = Scene.v().getSootClass(clazzName);
            for (SootMethod m : sootClass.getMethods()) {
                if (m.getName().equals(methodName)) {
                    return m;
                }
            }
        } catch (RuntimeException e) {
            System.err.println("Cannot resolve SootClass: " + clazzName);
        }
        return null;
    }

    private static class SimpleCallChainNode {
        public String file;
        public int line;
        public String method;
        @JsonProperty("class")
        public String clazz;
    }
    private static class RawCallChain {
        public String target_class;
        public String target_method;
        public List<SimpleCallChainNode> stack;
    }

    public void loadCallChainsFromJson() throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        // The dynamic hook may attach extra fields (e.g. "arguments") that the
        // static model does not consume; ignore them instead of failing.
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

        List<RawCallChain> rawChains = mapper.readValue(
                new File(callChainPath),
                new TypeReference<List<RawCallChain>>() {}
        );

        for (RawCallChain raw : rawChains) {
            CallChain callChain = new CallChain();
            callChain.setTarget_class(raw.target_class);
            callChain.setTarget_method(raw.target_method);

            List<CallChainNode> resolvedStack = new ArrayList<>();
            for (SimpleCallChainNode simpleNode : raw.stack) {
                SootMethod sootMethod = resolveSootMethod(simpleNode.clazz, simpleNode.method);
                if (sootMethod != null) {
                    CallChainNode node = new CallChainNode();
                    node.setFilename(simpleNode.file);
                    node.setLine(simpleNode.line);
                    node.setMethod(sootMethod);
                    resolvedStack.add(node);
                }/* else {
                    System.err.println("Failed to resolve method: " + simpleNode.clazz + "." + simpleNode.method);
                }*/
            }

            callChain.setStack(resolvedStack);
            if(checkValidCallChain(callChain)) {
                allCallChain.add(callChain);
            }
        }
    }

    private boolean checkValidCallChain(CallChain callChain){
        List<CallChainNode> stack = callChain.getStack();
        if (stack == null) {
            return false;
        }

        boolean isCallNode = true;
        for (CallChainNode callChainNode : stack) {
            SootMethod currentMethod = callChainNode.getMethod();

            if(isCallNode){
                isCallNode = false;
                continue;
            }

            if (isReflectMethod(currentMethod) || isNativeMethod(currentMethod)) {
                continue;
            }

            return !isSystemMethod(currentMethod);
        }

        return false;
    }




}
