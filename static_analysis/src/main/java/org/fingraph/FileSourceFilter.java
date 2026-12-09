package org.fingraph;

import org.fingraph.BasicGraphGen.SourceSinkFindResult;
import soot.Scene;
import soot.SootField;
import soot.SootMethod;
import soot.Unit;
import soot.Value;
import soot.jimple.ArrayRef;
import soot.jimple.AssignStmt;
import soot.jimple.CastExpr;
import soot.jimple.DefinitionStmt;
import soot.jimple.FieldRef;
import soot.jimple.InstanceInvokeExpr;
import soot.jimple.InvokeExpr;
import soot.jimple.Stmt;
import soot.jimple.StringConstant;
import soot.jimple.infoflow.results.ResultSourceInfo;
import soot.jimple.infoflow.solver.cfg.IInfoflowCFG;
import soot.jimple.infoflow.sourcesSinks.definitions.ISourceSinkDefinition;
import soot.jimple.toolkits.callgraph.CallGraph;
import soot.jimple.toolkits.callgraph.Edge;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps only file-read / command-execution sources that are actually useful:
 * the first parameter of the source API must resolve to a filename or a
 * command line, and that value must look fingerprint-related.
 *
 * <p>Only APIs whose first parameter carries the filename or the command are
 * listed as sources (constructors of {@code FileInputStream}/{@code FileReader}/
 * {@code RandomAccessFile}/{@code Scanner}, {@code openFileInput},
 * {@code AssetManager.open}, {@code Files.readAll*}, {@code Runtime.exec},
 * {@code ProcessBuilder}).  Plain {@code read()}/{@code readLine()} methods are
 * deliberately NOT sources: their parameters do not say which file is read.
 *
 * <p>Resolution is use-site sensitive: from the source call it walks backwards
 * to the definition that reaches that call, then through {@code new File(...)},
 * string concatenation and caller arguments.  A value from a later, unrelated
 * call site is therefore not picked up just because the dex register was
 * reused.  If no fingerprint-looking constant can be recovered, the source is
 * discarded instead of keeping an unrelated I/O call.
 */
public class FileSourceFilter {

    public enum SourceKind {
        FILE,
        COMMAND,
        OTHER
    }

    private static final int MAX_DEPTH = 6;
    private static final int MAX_CALLERS = 100;
    private static final Pattern QUOTED = Pattern.compile("\"([^\"]*)\"|'([^']*)'");

    private final IInfoflowCFG cfg;
    private final FingerprintPatterns patterns = FingerprintPatterns.get();

    public FileSourceFilter(IInfoflowCFG cfg) {
        this.cfg = cfg;
    }

    // ------------------------------------------------------------------ //
    // Flow-based sources (FlowDroid results)
    // ------------------------------------------------------------------ //
    public SourceKind sourceKind(ResultSourceInfo source) {
        String signature = signatureOf(source.getStmt());
        if (signature == null) {
            return SourceKind.OTHER;
        }
        if (patterns.isFileSignature(signature)) {
            return SourceKind.FILE;
        }
        if (patterns.isCommandSignature(signature)) {
            return SourceKind.COMMAND;
        }
        return SourceKind.OTHER;
    }

    public boolean isFingerprintSource(ResultSourceInfo source, SourceKind kind) {
        if (kind == SourceKind.OTHER) {
            return true;
        }
        for (String candidate : extractCandidates(source)) {
            if (kind == SourceKind.FILE && patterns.isFingerprintFile(candidate)) {
                return true;
            }
            if (kind == SourceKind.COMMAND && patterns.isFingerprintCommand(candidate)) {
                return true;
            }
        }
        return false;
    }

    public List<String> extractCandidates(ResultSourceInfo source) {
        Set<String> out = new LinkedHashSet<>();
        Stmt stmt = source.getStmt();
        SootMethod method = cfg == null ? null : cfg.getMethodOf(stmt);
        resolveSourceStmt(stmt, method, cfg, out, new HashSet<>(), new HashSet<>(), 0);
        return new ArrayList<>(out);
    }

    // ------------------------------------------------------------------ //
    // Static sources (constructGraphStatic)
    // ------------------------------------------------------------------ //
    public static void filterStaticSources(SourceSinkFindResult ssfr) {
        if (ssfr == null || ssfr.sourceMethods == null) {
            return;
        }
        FingerprintPatterns p = FingerprintPatterns.get();
        Iterator<Map.Entry<SootMethod, Set<ISourceSinkDefinition>>> it =
                ssfr.sourceMethods.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<SootMethod, Set<ISourceSinkDefinition>> entry = it.next();
            SootMethod container = entry.getKey();
            Set<ISourceSinkDefinition> kept = new LinkedHashSet<>();
            for (ISourceSinkDefinition def : entry.getValue()) {
                String signature = def.toString();
                if (!p.isFileOrCommandSignature(signature)) {
                    kept.add(def);
                    continue;
                }
                Set<String> candidates = new LinkedHashSet<>();
                collectSourceArguments(container, signature, candidates);
                boolean command = p.isCommandSignature(signature);
                boolean matched = false;
                for (String candidate : candidates) {
                    if (command ? p.isFingerprintCommand(candidate)
                            : p.isFingerprintFile(candidate)) {
                        matched = true;
                        break;
                    }
                }
                if (matched) {
                    kept.add(def);
                }
            }
            if (kept.isEmpty()) {
                it.remove();
            } else {
                entry.setValue(kept);
            }
        }
    }

    private static void collectSourceArguments(SootMethod container, String signature,
                                               Set<String> out) {
        if (container == null || !container.hasActiveBody()) {
            return;
        }
        String wanted = normalizeSignature(signature);
        for (Unit unit : container.getActiveBody().getUnits()) {
            if (!(unit instanceof Stmt stmt) || !stmt.containsInvokeExpr()) {
                continue;
            }
            InvokeExpr invoke = stmt.getInvokeExpr();
            if (!normalizeSignature(invoke.getMethod().getSignature()).equals(wanted)) {
                continue;
            }
            if (invoke.getArgCount() > 0) {
                resolveValue(invoke.getArg(0), container, stmt, null, out,
                        new HashSet<>(), new HashSet<>(), 0);
            }
        }
    }

    // ------------------------------------------------------------------ //
    // Value provenance
    // ------------------------------------------------------------------ //
    private static void resolveSourceStmt(Stmt stmt, SootMethod method, IInfoflowCFG cfg,
                                          Set<String> out, Set<Value> visited,
                                          Set<String> visitedMethods, int depth) {
        if (stmt == null || !stmt.containsInvokeExpr()) {
            return;
        }
        InvokeExpr invoke = stmt.getInvokeExpr();
        if (invoke.getArgCount() > 0) {
            resolveValue(invoke.getArg(0), method, stmt, cfg, out,
                    visited, visitedMethods, depth);
        }
    }

    private static void resolveValue(Value value, SootMethod method, Stmt useStmt,
                                     IInfoflowCFG cfg, Set<String> out, Set<Value> visited,
                                     Set<String> visitedMethods, int depth) {
        if (value == null || depth > MAX_DEPTH || !visited.add(value)) {
            return;
        }
        if (value instanceof StringConstant sc) {
            if (sc.value != null && !sc.value.isEmpty()) {
                out.add(sc.value);
            }
            return;
        }
        if (value instanceof CastExpr cast) {
            resolveValue(cast.getOp(), method, useStmt, cfg, out, visited, visitedMethods, depth + 1);
            return;
        }
        if (value instanceof ArrayRef array) {
            resolveValue(array.getBase(), method, useStmt, cfg, out, visited, visitedMethods, depth + 1);
            resolveValue(array.getIndex(), method, useStmt, cfg, out, visited, visitedMethods, depth + 1);
            return;
        }
        if (value instanceof FieldRef fieldRef) {
            addFieldConstants(fieldRef.getField(), out);
            return;
        }
        if (value instanceof InvokeExpr invoke) {
            for (Value arg : invoke.getArgs()) {
                resolveValue(arg, method, useStmt, cfg, out, visited, visitedMethods, depth + 1);
            }
            if (invoke instanceof InstanceInvokeExpr instance) {
                resolveValue(instance.getBase(), method, useStmt, cfg, out,
                        visited, visitedMethods, depth + 1);
            }
            return;
        }
        if (!(value instanceof soot.Local local) || method == null || !method.hasActiveBody()) {
            return;
        }

        // The source argument is a parameter of a helper method: follow the
        // caller argument at the matching position.
        int paramIndex = parameterIndex(method, local);
        if (paramIndex >= 0) {
            resolveCallerArgument(method, paramIndex, cfg, out, visited, visitedMethods, depth + 1);
        }

        List<Unit> units = new ArrayList<>(method.getActiveBody().getUnits());
        int useIndex = useStmt == null ? units.size() : units.indexOf(useStmt);
        if (useIndex < 0) {
            useIndex = units.size();
        }

        // Nearest reaching definition, not every definition of a reused dex
        // register.  Array element writes are all kept because a command is
        // usually assembled from several elements.
        DefinitionStmt lastDef = null;
        int lastArrayAllocIndex = -1;
        int lastInitIndex = -1;
        Stmt lastInitStmt = null;
        List<AssignStmt> arrayWrites = new ArrayList<>();
        List<Stmt> builderUses = new ArrayList<>();
        for (int i = 0; i < useIndex; i++) {
            if (!(units.get(i) instanceof Stmt stmt)) {
                continue;
            }
            if (stmt instanceof DefinitionStmt def && def.getLeftOp().equals(local)) {
                lastDef = def;
                Value right = def.getRightOp();
                if (right instanceof soot.jimple.NewArrayExpr
                        || right instanceof soot.jimple.NewMultiArrayExpr) {
                    lastArrayAllocIndex = i;
                }
            }
            if (stmt instanceof AssignStmt assign
                    && assign.getLeftOp() instanceof ArrayRef arrayRef
                    && arrayRef.getBase().equals(local)) {
                arrayWrites.add(assign);
            }
            if (stmt.containsInvokeExpr()) {
                InvokeExpr invoke = stmt.getInvokeExpr();
                if (invoke instanceof InstanceInvokeExpr instance
                        && instance.getBase().equals(local)) {
                    String name = invoke.getMethod().getName();
                    if ("<init>".equals(name) || "init".equals(name)) {
                        lastInitIndex = i;
                        lastInitStmt = stmt;
                    } else {
                        builderUses.add(stmt);
                    }
                }
            }
        }
        if (lastDef != null) {
            resolveValue(lastDef.getRightOp(), method, lastDef, cfg, out,
                    visited, visitedMethods, depth + 1);
        }
        if (lastInitStmt != null) {
            for (Value arg : lastInitStmt.getInvokeExpr().getArgs()) {
                resolveValue(arg, method, lastInitStmt, cfg, out,
                        visited, visitedMethods, depth + 1);
            }
        }
        for (AssignStmt assign : arrayWrites) {
            if (lastArrayAllocIndex >= 0 && units.indexOf(assign) <= lastArrayAllocIndex) {
                continue;
            }
            resolveValue(assign.getRightOp(), method, assign, cfg, out,
                    visited, visitedMethods, depth + 1);
        }
        for (Stmt stmt : builderUses) {
            if (lastInitIndex >= 0 && units.indexOf(stmt) <= lastInitIndex) {
                continue;
            }
            for (Value arg : stmt.getInvokeExpr().getArgs()) {
                resolveValue(arg, method, stmt, cfg, out, visited, visitedMethods, depth + 1);
            }
        }
    }

    private static int parameterIndex(SootMethod method, soot.Local local) {
        if (method == null || !method.hasActiveBody()) {
            return -1;
        }
        List<soot.Local> params = method.getActiveBody().getParameterLocals();
        int offset = Math.max(0, params.size() - method.getParameterCount());
        for (int i = 0; i < method.getParameterCount(); i++) {
            int index = i + offset;
            if (index < params.size() && params.get(index).equals(local)) {
                return i;
            }
        }
        return -1;
    }

    private static void resolveCallerArgument(SootMethod callee, int index, IInfoflowCFG cfg,
                                              Set<String> out, Set<Value> visited,
                                              Set<String> visitedMethods, int depth) {
        if (depth > MAX_DEPTH) {
            return;
        }
        String key = callee.getSignature() + "#" + index;
        if (!visitedMethods.add(key)) {
            return;
        }

        if (cfg != null) {
            int count = 0;
            for (Unit unit : cfg.getCallersOf(callee)) {
                if (++count > MAX_CALLERS || !(unit instanceof Stmt callStmt)
                        || !callStmt.containsInvokeExpr()) {
                    continue;
                }
                InvokeExpr invoke = callStmt.getInvokeExpr();
                if (!sameMethod(invoke.getMethod(), callee) || invoke.getArgCount() <= index) {
                    continue;
                }
                resolveValue(invoke.getArg(index), cfg.getMethodOf(unit), callStmt, cfg, out,
                        visited, visitedMethods, depth + 1);
            }
            return;
        }

        if (!Scene.v().hasCallGraph()) {
            return;
        }
        CallGraph callGraph = Scene.v().getCallGraph();
        Iterator<Edge> edges = callGraph.edgesInto(callee);
        int count = 0;
        while (edges.hasNext() && count++ < MAX_CALLERS) {
            Edge edge = edges.next();
            SootMethod caller = edge.src();
            Unit unit = edge.srcUnit();
            if (unit instanceof Stmt callStmt && callStmt.containsInvokeExpr()) {
                InvokeExpr invoke = callStmt.getInvokeExpr();
                if (sameMethod(invoke.getMethod(), callee) && invoke.getArgCount() > index) {
                    resolveValue(invoke.getArg(index), caller, callStmt, null, out,
                            visited, visitedMethods, depth + 1);
                    continue;
                }
            }
            // RTA sometimes reports a coarse call site; fall back to the exact
            // invoke statements targeting this callee.
            if (caller != null && caller.hasActiveBody()) {
                for (Unit callerUnit : caller.getActiveBody().getUnits()) {
                    if (!(callerUnit instanceof Stmt callStmt)
                            || !callStmt.containsInvokeExpr()) {
                        continue;
                    }
                    InvokeExpr invoke = callStmt.getInvokeExpr();
                    if (sameMethod(invoke.getMethod(), callee) && invoke.getArgCount() > index) {
                        resolveValue(invoke.getArg(index), caller, callStmt, null, out,
                                visited, visitedMethods, depth + 1);
                    }
                }
            }
        }
    }

    private static boolean sameMethod(SootMethod first, SootMethod second) {
        return first != null && second != null
                && normalizeSignature(first.getSignature())
                .equals(normalizeSignature(second.getSignature()));
    }

    private static void addFieldConstants(SootField field, Set<String> out) {
        if (field == null || !field.isStatic()
                || !"java.lang.String".equals(field.getType().toString())) {
            return;
        }
        soot.tagkit.Tag tag = field.getTag("ConstantValueTag");
        if (tag == null) {
            return;
        }
        Matcher m = QUOTED.matcher(tag.toString());
        while (m.find()) {
            String value = m.group(1) != null ? m.group(1) : m.group(2);
            if (value != null && !value.isEmpty()) {
                out.add(value);
            }
        }
    }

    private static String signatureOf(Stmt stmt) {
        if (stmt == null || !stmt.containsInvokeExpr()) {
            return null;
        }
        return stmt.getInvokeExpr().getMethod().getSignature();
    }

    private static String normalizeSignature(String signature) {
        return signature == null ? "" : signature.replaceAll("\\s+", "");
    }

    // ------------------------------------------------------------------ //
    // Backward-compatible helpers
    // ------------------------------------------------------------------ //
    /** @deprecated use {@link #sourceKind(ResultSourceInfo)} */
    @Deprecated
    public boolean isFileReaderSource(ResultSourceInfo source) {
        return sourceKind(source) != SourceKind.OTHER;
    }

    /** @deprecated use {@link #isFingerprintSource(ResultSourceInfo, SourceKind)} */
    @Deprecated
    public boolean fileForFingerprint(String filename) {
        return patterns.isFingerprintFile(filename);
    }
}
