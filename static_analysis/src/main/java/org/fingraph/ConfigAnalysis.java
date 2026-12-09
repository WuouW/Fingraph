package org.fingraph;

import soot.jimple.infoflow.InfoflowConfiguration;
import soot.jimple.infoflow.android.InfoflowAndroidConfiguration;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

import static soot.jimple.infoflow.InfoflowConfiguration.DataFlowSolver.*;
import static soot.jimple.infoflow.InfoflowConfiguration.PathBuildingAlgorithm.ContextInsensitive;
import static soot.jimple.infoflow.InfoflowConfiguration.PathReconstructionMode.Fast;

public class ConfigAnalysis {

    private final Properties configProps;
    private final String apkPath;
    private final String apkDirPath;

    public ConfigAnalysis(String apkPath) throws IOException {
        this.apkPath = apkPath;
        File apkFile = new File(apkPath);
        File outputDir = new File(apkFile.getParentFile(), apkFile.getName().replaceAll("\\.apk$", ""));
        this.apkDirPath = outputDir.getCanonicalPath().replace(File.separatorChar, '/');
        this.configProps = loadProperties();
    }

    private Properties loadProperties() throws IOException {
        Properties props = new Properties();
        try (InputStream input = new FileInputStream("./config.properties")) {
            props.load(input);
        }
        return props;
    }

    public InfoflowAndroidConfiguration getFlowDroidConfig() {
        // Required basic configs
        String androidPlatformPath = configProps.getProperty("android.platform.path");
        String sourceSinkFile = configProps.getProperty("source_sink.file");

        // Optional fine-tuning configs with defaults
        String cgAlgoStr = configProps.getProperty("callgraph.algorithm", "SPARK");
        String codeEliminationModeStr = configProps.getProperty("code.elimination.mode", "NoCodeElimination");
        String implicitFlowModeStr = configProps.getProperty("implicit.flow.mode", "AllImplicitFlows");
        String callbackAnalyzerStr = configProps.getProperty("callback.analyzer", "Fast");
        boolean enableReflection = Boolean.parseBoolean(configProps.getProperty("enable.reflection", "true"));
        boolean enableCallbacks = Boolean.parseBoolean(configProps.getProperty("enable.callbacks", "true"));
        boolean mergeDexFiles = Boolean.parseBoolean(configProps.getProperty("merge.dex.files", "true"));
        boolean logSourcesAndSinks = Boolean.parseBoolean(configProps.getProperty("log.sources.sinks", "true"));
        String pathReconstructionModeStr = configProps.getProperty("path.reconstruction.mode", "Precise");

        InfoflowAndroidConfiguration config = new InfoflowAndroidConfiguration();

        config.getAnalysisFileConfig().setTargetAPKFile(new File(apkPath));
        config.getAnalysisFileConfig().setAndroidPlatformDir(new File(androidPlatformPath));
        config.getAnalysisFileConfig().setSourceSinkFile(new File(sourceSinkFile));

        config.setCallgraphAlgorithm(InfoflowConfiguration.CallgraphAlgorithm.valueOf(cgAlgoStr));
        config.setCodeEliminationMode(InfoflowConfiguration.CodeEliminationMode.valueOf(codeEliminationModeStr));
        config.setEnableReflection(enableReflection);
        config.setImplicitFlowMode(InfoflowConfiguration.ImplicitFlowMode.valueOf(implicitFlowModeStr));
        config.setMergeDexFiles(mergeDexFiles);
        config.setLogSourcesAndSinks(logSourcesAndSinks);

        config.getSolverConfiguration().setDataFlowSolver(ContextFlowSensitive);
        config.getSolverConfiguration().setMaxJoinPointAbstractions(20);

        config.getPathConfiguration().setPathReconstructionMode(Fast);
        config.getPathConfiguration().setPathBuildingAlgorithm(ContextInsensitive);

        //config.getAccessPathConfiguration().setAccessPathLength(3);

        //config.setOneComponentAtATime(true);

        config.getCallbackConfig().setEnableCallbacks(enableCallbacks);
        config.getCallbackConfig().setCallbackAnalyzer(InfoflowAndroidConfiguration.CallbackAnalyzer.valueOf(callbackAnalyzerStr));
        //config.getPathConfiguration().setPathReconstructionMode(InfoflowConfiguration.PathReconstructionMode.valueOf(pathReconstructionModeStr));

        // Output path logic: app_dir/<appname_without_apk>/flow-report.xml
        File outputDir = new File(apkDirPath);
        if (!outputDir.exists()) {
            outputDir.mkdirs();
        }
        File outputFile = new File(outputDir, "flow-report.xml");
        config.getAnalysisFileConfig().setOutputFile(outputFile.getAbsolutePath());

        config.setTaintAnalysisEnabled(false);

        return config;
    }

    public String getApkPath(){
        return apkPath;
    }

    public String getApkDirPath(){
        return apkDirPath;
    }


}
