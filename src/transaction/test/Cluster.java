package transaction.test;

import transaction.CustomerManager;
import transaction.ResourceManager;
import transaction.StockManager;
import transaction.TransactionManager;
import transaction.WorkflowController;
import transaction.util.Config;
import transaction.util.RmiUtil;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.rmi.Remote;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Starts and stops the seven processes of the system (TM, four RMs, WC) so
 * that tests can simulate real crashes and restarts. All processes run in the
 * project directory and read {@code conf/ddb.conf}.
 */
public final class Cluster {

    public static final String TM = "TM";
    public static final String WC = "WC";
    public static final String FLIGHTS = ResourceManager.RMINameFlights;
    public static final String ROOMS = ResourceManager.RMINameRooms;
    public static final String CARS = ResourceManager.RMINameCars;
    public static final String CUSTOMERS = ResourceManager.RMINameCustomers;

    private final Map<String, Process> processes = new LinkedHashMap<>();
    private final String javaBin;
    private final String classpath;
    private final File logDir = new File("out/logs");
    private final File dataDir = new File(Config.dataDir());

    public Cluster() {
        this.javaBin = new File(new File(System.getProperty("java.home"), "bin"),
                isWindows() ? "java.exe" : "java").getPath();
        this.classpath = System.getProperty("java.class.path");
        logDir.mkdirs();
    }

    /** Deletes the logs of the previous run. */
    public void clearLogs() {
        File[] files = logDir.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (!file.delete()) {
                System.err.println("cannot delete " + file);
            }
        }
    }

    /** Deletes all persisted data. Call only while every process is stopped. */
    public void wipeData() throws IOException {
        if (!dataDir.exists()) {
            return;
        }
        File[] files = dataDir.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            Files.deleteIfExists(file.toPath());
        }
    }

    public void startAll() throws Exception {
        start(TM);
        start(FLIGHTS);
        start(ROOMS);
        start(CARS);
        start(CUSTOMERS);
        start(WC);
    }

    public void start(String component) throws Exception {
        ProcessBuilder builder;
        switch (component) {
            case TM:
                builder = command("transaction.launcher.TmMain");
                break;
            case WC:
                builder = command("transaction.launcher.WcMain");
                break;
            case FLIGHTS:
            case ROOMS:
            case CARS:
            case CUSTOMERS:
                builder = command("transaction.launcher.RmMain", component);
                break;
            default:
                throw new IllegalArgumentException("unknown component: " + component);
        }

        File log = logFile(component);
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(log));
        Process process = builder.start();
        processes.put(component, process);

        awaitBound(component);
    }

    public void stop(String component) {
        Process process = processes.remove(component);
        if (process == null || !process.isAlive()) {
            return;
        }
        process.destroyForcibly();
        try {
            process.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public void restart(String component) throws Exception {
        stop(component);
        start(component);
    }

    public void stopAll() {
        List<String> names = new ArrayList<>(processes.keySet());
        java.util.Collections.reverse(names); // WC first, TM last
        for (String name : names) {
            stop(name);
        }
    }

    public boolean isAlive(String component) {
        Process process = processes.get(component);
        return process != null && process.isAlive();
    }

    public WorkflowController wc() throws Exception {
        return await(WorkflowController.RMIName, Config.port("wc.port"), WorkflowController.class);
    }

    public TransactionManager tm() throws Exception {
        return await(TransactionManager.RMIName, Config.port("tm.port"), TransactionManager.class);
    }

    public StockManager stock(String rmName) throws Exception {
        return await(rmName, RmiUtil.rmPort(rmName), StockManager.class);
    }

    public CustomerManager customers() throws Exception {
        return await(CUSTOMERS, RmiUtil.rmPort(CUSTOMERS), CustomerManager.class);
    }

    /** Looks a component up until the deadline; starts counting after bind. */
    public <T extends Remote> T await(String name, int port, Class<T> type) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        Exception last = null;
        while (System.currentTimeMillis() < deadline) {
            try {
                return RmiUtil.lookup(name, port, type);
            } catch (Exception e) {
                last = e;
                Thread.sleep(100);
            }
        }
        throw new IllegalStateException(name + " did not bind on port " + port, last);
    }

    public void awaitDead(String component) {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            if (!isAlive(component)) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        throw new IllegalStateException(component + " did not die");
    }

    private void awaitBound(String component) throws Exception {
        int port;
        String name;
        Class<? extends Remote> type;
        switch (component) {
            case TM:
                port = Config.port("tm.port");
                name = TransactionManager.RMIName;
                type = TransactionManager.class;
                break;
            case WC:
                port = Config.port("wc.port");
                name = WorkflowController.RMIName;
                type = WorkflowController.class;
                break;
            default:
                port = RmiUtil.rmPort(component);
                name = component;
                type = ResourceManager.class;
                break;
        }
        await(name, port, type);
    }

    private ProcessBuilder command(String className, String... args) {
        List<String> command = new ArrayList<>();
        command.add(javaBin);
        command.add("-cp");
        command.add(classpath);
        command.add(className);
        java.util.Collections.addAll(command, args);
        return new ProcessBuilder(command);
    }

    private File logFile(String component) {
        return new File(logDir, component + ".log");
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    }