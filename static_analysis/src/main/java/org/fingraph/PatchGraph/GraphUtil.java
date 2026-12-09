package org.fingraph.PatchGraph;

import soot.SootClass;
import soot.SootMethod;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class GraphUtil {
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

    private static final Set<String> LIFECYCLE_METHODS = new HashSet<>(Arrays.asList(
            "onCreate",
            "onStart",
            "onResume",
            "onPause",
            "onStop",
            "onDestroy",
            "onRestart",
            "onSaveInstanceState",
            "onRestoreInstanceState",
            "onNewIntent",
            "onActivityResult",
            "onRequestPermissionsResult"
    ));

    public static boolean isSystemMethod(SootMethod method) {
        String className = method.getDeclaringClass().getName();
        for (String prefix : SYSTEM_PACKAGE_PREFIXES) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isReflectMethod(SootMethod method) {
        String sig = method.getSignature();
        return sig.contains("java.lang.reflect.Method:") && sig.contains("invoke");
    }

    public static boolean isNativeMethod(SootMethod method) {
        return method.isNative();
    }

    public static boolean isLifecycleMethod(SootMethod method){
        String methodName = method.getName();
        if (!LIFECYCLE_METHODS.contains(methodName)) {
            return false;
        }

        SootClass declaringClass = method.getDeclaringClass();
        while (declaringClass.hasSuperclass()) {
            String superName = declaringClass.getSuperclass().getName();
            if (superName.equals("android.app.Activity") ||
                    superName.equals("androidx.appcompat.app.AppCompatActivity") ||
                    superName.equals("android.app.Fragment") ||
                    superName.equals("androidx.fragment.app.Fragment") ||
                    superName.equals("android.app.Service")) {
                return true;
            }
            declaringClass = declaringClass.getSuperclass();
        }

        return false;
    }
}
