package org.fingraph;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.fingraph.graph.PartialProgramGraph;
import org.xmlpull.v1.XmlPullParserException;
import soot.jimple.infoflow.android.InfoflowAndroidConfiguration;
import soot.jimple.infoflow.android.SetupApplication;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.URISyntaxException;
import java.util.Set;
import java.util.concurrent.*;

public class Main {
    private static final Logger logger = LoggerFactory.getLogger(Main.class);

    /** Machine-readable performance marker, one per line. */
    private static void perf(String key, long value) {
        System.out.println("PERF " + key + "=" + value);
        System.out.flush();
    }

    public static void main(String[] args) throws URISyntaxException, IOException, XmlPullParserException {
        if (args.length == 0) {
            System.err.println("Need to add the apk path.");
            return;
        }
        String apkPath = args[0];
        long tMain = System.currentTimeMillis();

        // Sample the real heap usage; summing per-pool peaks overestimates.
        final long[] peakHeap = new long[1];
        Thread heapSampler = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                long used = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
                if (used > peakHeap[0]) {
                    peakHeap[0] = used;
                }
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    break;
                }
            }
        });
        heapSampler.setDaemon(true);
        heapSampler.start();

        ConfigAnalysis ca = new ConfigAnalysis(apkPath);
        final InfoflowAndroidConfiguration config = ca.getFlowDroidConfig();
        ResultsGraphGen resultsHandler = new ResultsGraphGen(ca.getApkDirPath());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        Future<?> future = executor.submit(() -> {
            try {
                SetupApplication app = new SetupApplication(config);
                app.setCallbackFile("./AndroidCallbacks.txt");

                long t0 = System.currentTimeMillis();
                app.runInfoflow();
                perf("infoflow_ms", System.currentTimeMillis() - t0);

                long t1 = System.currentTimeMillis();
                resultsHandler.constructGraphGeneral(app);
                perf("graph_general_ms", System.currentTimeMillis() - t1);
            } catch (Exception e) {
                logger.error("{}: error during analysis", apkPath, e);
                System.out.println("Working directory: " + System.getProperty("user.dir"));
                System.out.println(apkPath + ": error");
            }
        });

        int timeoutMinutes = 120;
        try {
            timeoutMinutes = Integer.parseInt(System.getProperty("static.timeout.minutes", "120"));
        } catch (NumberFormatException ignored) {
        }
        try {
            future.get(timeoutMinutes, TimeUnit.MINUTES);
        } catch (TimeoutException e) {
            logger.error("Analysis timed out after {} minutes. Continuing with dynamic graphs...",
                    timeoutMinutes);
            future.cancel(true);
        } catch (Exception e) {
            System.err.println("Unexpected error during analysis: " + e.getMessage());
        } finally {
            executor.shutdownNow();
        }
        perf("wait_ms", System.currentTimeMillis() - tMain);

        long t2 = System.currentTimeMillis();
        try {
            resultsHandler.constructGraphDynamic();
        } catch (Exception e) {
            // A timeout may leave no callgraph behind. The dynamic graphs from
            // the collected call chains can still be written.
            System.err.println("Dynamic graph construction failed (continuing): " + e);
        }
        perf("dynamic_patch_ms", System.currentTimeMillis() - t2);

        Set<PartialProgramGraph> graphs = resultsHandler.getGraphs();
        long t3 = System.currentTimeMillis();
        String filePath = ca.getApkDirPath() + "/pcg.json";
        FeatureCollector featureCollector = new FeatureCollector(graphs);
        featureCollector.collectFeature(filePath);

        Set<PartialProgramGraph> graphsStatic = resultsHandler.getStaticGraphs();
        String filePathStatic = ca.getApkDirPath() + "/pcg_static.json";
        FeatureCollector featureCollectorStatic = new FeatureCollector(graphsStatic);
        featureCollectorStatic.collectFeature(filePathStatic);

        Set<PartialProgramGraph> graphsDynamic = resultsHandler.getDynamicGraphs();
        String filePathDynamic = ca.getApkDirPath() + "/pcg_dynamic.json";
        FeatureCollector featureCollectorDynamic = new FeatureCollector(graphsDynamic);
        featureCollectorDynamic.collectFeature(filePathDynamic);
        perf("write_ms", System.currentTimeMillis() - t3);

        heapSampler.interrupt();
        perf("peak_heap_bytes", peakHeap[0]);
        perf("max_heap_bytes", Runtime.getRuntime().maxMemory());
        perf("total_ms", System.currentTimeMillis() - tMain);

        System.out.println("the length of graph is: " + graphs.size());

        System.exit(0);
    }
}
