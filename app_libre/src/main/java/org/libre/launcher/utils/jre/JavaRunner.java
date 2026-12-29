package org.libre.launcher.utils.jre;

import static org.libre.launcher.Tools.NATIVE_LIB_DIR;

import android.content.Context;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;

import androidx.annotation.NonNull;

import org.libre.launcher.Architecture;
import org.libre.launcher.Logger;
import org.libre.launcher.Tools;
import org.libre.launcher.authenticator.AuthGuard;
import org.libre.launcher.awt.AWTView;
import org.libre.launcher.multirt.MultiRTUtils;
import org.libre.launcher.multirt.Runtime;
import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.utils.JREUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.ListIterator;
import java.util.Objects;
import java.util.TimeZone;

public class JavaRunner {

    private static boolean getCacioJavaArgs(List<String> javaArgList, int javaVersion) {
        boolean isJava8 = javaVersion == 8;
        if (isJava8) {
            StringBuilder cacioClasspath = createCacioClasspath();
            if (cacioClasspath.length() <= "-Xbootclasspath/p".length()) {
                javaArgList.add("-Djava.awt.headless=true");
                return false;
            }
            // Caciocavallo config AWT-enabled version
            javaArgList.add("-Djava.awt.headless=false");
            javaArgList.add("-Dcacio.managed.screensize=" + AWTView.AWT_CANVAS_WIDTH + "x" + AWTView.AWT_CANVAS_HEIGHT);
            javaArgList.add("-Dcacio.font.fontmanager=sun.awt.X11FontManager");
            javaArgList.add("-Dcacio.font.fontscaler=sun.font.FreetypeFontScaler");
            javaArgList.add("-Dswing.defaultlaf=javax.swing.plaf.metal.MetalLookAndFeel");
            javaArgList.add("-Dawt.toolkit=net.java.openjdk.cacio.ctc.CTCToolkit");
            javaArgList.add("-Djava.awt.graphicsenv=net.java.openjdk.cacio.ctc.CTCGraphicsEnvironment");
            javaArgList.add(cacioClasspath.toString());
            return true;
        } else {
            File caciocavallo17AgentDir = new File(Tools.DIR_GAME_HOME, "caciocavallo17");
            File[] cacioJars = caciocavallo17AgentDir.listFiles((file, s) -> s.endsWith(".jar"));
            if (cacioJars == null || cacioJars.length < 1) {
                javaArgList.add("-Djava.awt.headless=true");
                if (javaVersion >= 24) {
                    javaArgList.add("--enable-native-access=ALL-UNNAMED");
                    javaArgList.add("--sun-misc-unsafe-memory-access=allow");
                }
                return false;
            }
            // Caciocavallo config AWT-enabled version
            javaArgList.add("-Djava.awt.headless=false");
            javaArgList.add("-Dcacio.managed.screensize=" + AWTView.AWT_CANVAS_WIDTH + "x" + AWTView.AWT_CANVAS_HEIGHT);
            javaArgList.add("-Dcacio.font.fontmanager=sun.awt.X11FontManager");
            javaArgList.add("-Dcacio.font.fontscaler=sun.font.FreetypeFontScaler");
            javaArgList.add("-Dswing.defaultlaf=javax.swing.plaf.metal.MetalLookAndFeel");
            javaArgList.add("-javaagent:" + cacioJars[0].getAbsolutePath());
            javaArgList.add("-Dawt.toolkit=com.github.caciocavallosilano.cacio.ctc.CTCToolkit");
            javaArgList.add("-Djava.awt.graphicsenv=com.github.caciocavallosilano.cacio.ctc.CTCGraphicsEnvironment");

            javaArgList.add("--add-exports=java.desktop/java.awt=ALL-UNNAMED");
            javaArgList.add("--add-exports=java.desktop/java.awt.peer=ALL-UNNAMED");
            javaArgList.add("--add-exports=java.desktop/sun.awt.image=ALL-UNNAMED");
            javaArgList.add("--add-exports=java.desktop/sun.java2d=ALL-UNNAMED");
            javaArgList.add("--add-exports=java.desktop/sun.java2d.pipe=ALL-UNNAMED");
            javaArgList.add("--add-exports=java.desktop/java.awt.dnd.peer=ALL-UNNAMED");
            javaArgList.add("--add-exports=java.desktop/sun.awt=ALL-UNNAMED");
            javaArgList.add("--add-exports=java.desktop/sun.awt.event=ALL-UNNAMED");
            javaArgList.add("--add-exports=java.desktop/sun.awt.datatransfer=ALL-UNNAMED");
            javaArgList.add("--add-exports=java.desktop/sun.font=ALL-UNNAMED");
            javaArgList.add("--add-opens=java.base/java.util=ALL-UNNAMED");
            javaArgList.add("--add-opens=java.desktop/java.awt=ALL-UNNAMED");
            javaArgList.add("--add-opens=java.desktop/sun.font=ALL-UNNAMED");
            javaArgList.add("--add-opens=java.desktop/sun.java2d=ALL-UNNAMED");
            javaArgList.add("--add-opens=java.base/java.lang.reflect=ALL-UNNAMED");
            if (javaVersion >= 24) {
                javaArgList.add("--enable-native-access=ALL-UNNAMED");
                javaArgList.add("--sun-misc-unsafe-memory-access=allow");
            }
            return true;
        }
    }

    @NonNull
    private static StringBuilder createCacioClasspath() {
        StringBuilder cacioClasspath = new StringBuilder();
        cacioClasspath.append("-Xbootclasspath/p");
        File cacioDir = new File(Tools.DIR_GAME_HOME, "caciocavallo");
        File[] cacioFiles = cacioDir.listFiles();
        if (cacioFiles != null) {
            for (File file : cacioFiles) {
                if (file.getName().endsWith(".jar")) {
                    cacioClasspath.append(":").append(file.getAbsolutePath());
                }
            }
        }
        return cacioClasspath;
    }

    /**
     *  Gives an argument list filled with both the user args
     *  and the auto-generated ones (eg. the window resolution).
     * @return A list filled with args.
     */
    private static List<String> getJavaArgs(String runtimeHome, List<String> userArguments) {
        String resolvFile;
        resolvFile = new File(Tools.DIR_DATA,"resolv.conf").getAbsolutePath();

        userArguments.add(0, "-Xms"+LauncherPreferences.PREF_RAM_ALLOCATION+"M");
        userArguments.add(0, "-Xmx"+LauncherPreferences.PREF_RAM_ALLOCATION+"M");

        ArrayList<String> overridableArguments = new ArrayList<>(Arrays.asList(
                "-Djava.home=" + runtimeHome,
                "-Djava.io.tmpdir=" + Tools.DIR_CACHE.getAbsolutePath(),
                "-Djna.boot.library.path=" + NATIVE_LIB_DIR,
                "-Duser.home=" + Tools.DIR_GAME_HOME,
                "-Duser.language=en",
                "-Duser.country=US",
                "-Dos.name=Linux",
                "-Dos.version=Android-" + Build.VERSION.RELEASE,
                "-Dmojo.path.game=" + Tools.DIR_GAME_NEW,
                "-Dmojo.path.account=" + Tools.DIR_ACCOUNT_NEW,
                "-Duser.timezone=" + TimeZone.getDefault().getID(),

                "-Dorg.lwjgl.vulkan.libname=libvulkan.so",
                "-Dorg.lwjgl.shaderc.libname=" + new File(NATIVE_LIB_DIR, "libshaderc.so").getAbsolutePath(),
                "-Dorg.lwjgl.sdl.libname=" + new File(NATIVE_LIB_DIR, "libSDL3.so").getAbsolutePath(),
                "-Dorg.lwjgl.system.allocator=system",
                //LWJGL 3 DEBUG FLAGS
                //"-Dorg.lwjgl.util.Debug=true",
                //"-Dorg.lwjgl.util.DebugFunctions=true",
                //"-Dorg.lwjgl.util.DebugLoader=true",
                "-Dext.net.resolvPath=" +resolvFile,
                "-Dlog4j2.formatMsgNoLookups=true", //Log4j RCE mitigation
                "-Dfml.earlyprogresswindow=false", //Forge 1.14+ workaround
                "-Dfml.disableEarlyDisplay=true",
                "-Dneoforge.earlyprogresswindow=false",
                "-Dneoforge.disableEarlyDisplay=true",
                "-Dforge.earlyprogresswindow=false",
                "-Dforge.forceNoStencil=true",
                "-Dterminal.ansi=true",
                "-Dterminal.jline=false",
                "-Djline.terminal=none",
                "-Dloader.disable_forked_guis=true",
                "-Djdk.lang.Process.launchMechanism=FORK", // Default is POSIX_SPAWN which requires starting jspawnhelper, which doesn't work on Android

                // Sodium, VulkanMod & More Culling Performance flags
                "-Dvulkanmod.renderdoc=false",
                "-Dsodium.workarounds.all=true",
                "-Dsodium.checks.issue2486=false",
                "-Dmoreculling.disable=false",

                // FPS & Low-Latency Garbage Collection Tuning for Android
                "-XX:+UnlockExperimentalVMOptions",
                "-XX:+UseG1GC",
                "-XX:G1NewSizePercent=20",
                "-XX:G1ReservePercent=15",
                "-XX:MaxGCPauseMillis=20",
                "-XX:+ParallelRefProcEnabled",
                "-XX:+AlwaysPreTouch",
                "-XX:+UseStringDeduplication",
                "-XX:CICompilerCount=2",
                "-Dio.netty.allocator.type=unpooled",
                "-Dio.netty.recycler.maxCapacityPerThread=0",
                "-Dsun.rmi.dgc.server.gcInterval=2147483646"
        ));
        if (NATIVE_LIB_DIR != null && new File(NATIVE_LIB_DIR, "libspirv-cross-c-shared.so").exists()) {
            overridableArguments.add("-Dorg.lwjgl.spvc.libname=" + new File(NATIVE_LIB_DIR, "libspirv-cross-c-shared.so").getAbsolutePath());
        }
        List<String> additionalArguments = new ArrayList<>();
        boolean userHasGc = false;
        boolean userSelectedG1 = false;
        for (String uarg : userArguments) {
            if (uarg.contains("+UseG1GC")) {
                userHasGc = true;
                userSelectedG1 = true;
            } else if (uarg.contains("-UseG1GC") || uarg.contains("UseZGC") || uarg.contains("UseSerialGC") || uarg.contains("UseParallelGC") || uarg.contains("UseShenandoahGC")) {
                userHasGc = true;
            }
        }

        for(String arg : overridableArguments) {
            if (userHasGc && !userSelectedG1 && (
                    arg.startsWith("-XX:+UseG1GC")
                    || arg.startsWith("-XX:G1NewSizePercent")
                    || arg.startsWith("-XX:G1ReservePercent")
                    || arg.startsWith("-XX:MaxGCPauseMillis")
                    || arg.startsWith("-XX:+UseStringDeduplication"))) {
                continue;
            }
            String strippedArg = arg.contains("=") ? arg.substring(0, arg.indexOf('=')) : arg;
            boolean add = true;
            for(String uarg : userArguments) {
                if(uarg.startsWith(strippedArg) || uarg.equals(arg)) {
                    add = false;
                    break;
                }
            }
            if(add)
                additionalArguments.add(arg);
            else
                Log.i("ArgProcessor","Arg skipped: "+arg);
        }

        //Add all the arguments
        userArguments.addAll(additionalArguments);
        return userArguments;
    }

    private static File getVmPath(File runtimeHomeDir, String arch, String flavor) {
        if(arch != null) return new File(runtimeHomeDir, "lib/"+arch+"/"+flavor+"/libjvm.so");
        else return new File(runtimeHomeDir, "lib/"+flavor+"/libjvm.so");
    }

    private static File findVmForArch(File runtimeHomeDir, String arch) {
        File finalPath;
        if((finalPath = getVmPath(runtimeHomeDir, arch, "server")).exists()) return finalPath;
        if((finalPath = getVmPath(runtimeHomeDir, arch, "client")).exists()) return finalPath;
        return null;
    }

    public static File findVmPath(File runtimeHomeDir, String runtimeArch) {
        File finalPath;
        if((finalPath = findVmForArch(runtimeHomeDir, null)) != null) return finalPath;
        switch (runtimeArch) {
            case "i386": case "i486": case "i586":
                if((finalPath = findVmForArch(runtimeHomeDir, "i386")) != null) return finalPath;
                if((finalPath = findVmForArch(runtimeHomeDir, "i486")) != null) return finalPath;
                if((finalPath = findVmForArch(runtimeHomeDir, "i586")) != null) return finalPath;
                break;
            default:
                if((finalPath = findVmForArch(runtimeHomeDir, runtimeArch)) != null) return finalPath;
        }
        return null;
    }

    private static void relocateLdLibPath(File vmPath, List<String> extraDirs) {
        // Java directory layout:
        // .../server/libjvm.so
        // .../libjava.so
        // and so on. Hotspot itself relies on this we also rely on this.
        File vmDir = Objects.requireNonNull(vmPath.getParentFile());
        File libsDir = Objects.requireNonNull(vmDir.getParentFile());
        String nativeDir = NATIVE_LIB_DIR;
        if (nativeDir == null && Tools.APP_CONTEXT != null && Tools.APP_CONTEXT.getApplicationInfo() != null) {
            nativeDir = Tools.APP_CONTEXT.getApplicationInfo().nativeLibraryDir;
            NATIVE_LIB_DIR = nativeDir;
        }
        StringBuilder libPathBuilder =  new StringBuilder()
                .append(libsDir.getAbsolutePath()).append(":")
                .append(nativeDir != null ? nativeDir : "").append(':')
                .append(vmDir.getAbsolutePath()).append(':')
                .append(new File(libsDir, "jli").getAbsolutePath());

        if (libsDir.getParentFile() != null && "lib".equals(libsDir.getParentFile().getName())) {
            libPathBuilder.append(':').append(libsDir.getParentFile().getAbsolutePath());
        }

        if(extraDirs != null) for(String path : extraDirs) {
            libPathBuilder.append(':').append(path);
        }

        String ldLibPath = libPathBuilder.toString();
        try {
            Os.setenv("LD_LIBRARY_PATH", ldLibPath, true);
        }catch (ErrnoException e) {
            throw new RuntimeException(e);
        }
        JREUtils.setLdLibraryPath(ldLibPath);
    }

    private static void setImmutableEnvVars(File jreHome) {
        try {
            Os.setenv("JAVA_HOME", jreHome.getAbsolutePath(), true);
            Os.setenv("HOME", Tools.DIR_GAME_HOME, true);
            Os.setenv("TMPDIR", Tools.DIR_CACHE.getAbsolutePath(), true);
            if (NATIVE_LIB_DIR != null) {
                Os.setenv("POJAV_NATIVE_LIB_DIR", NATIVE_LIB_DIR, true);
            }
        }catch (ErrnoException e) {
            throw new RuntimeException(e);
        }
    }

    private static boolean preprocessUserArgs(List<String> args) {
        ListIterator<String> iterator = args.listIterator();
        boolean hasJavaAgent = false;
        while(iterator.hasNext()) {
            String arg = iterator.next();
            if (arg == null || arg.trim().isEmpty()) {
                iterator.remove();
                continue;
            }
            if (AuthGuard.isJvmArgForbidden(arg)) {
                Log.w("JavaRunner", "Blocked forbidden JVM argument");
                iterator.remove();
                continue;
            }
            switch (arg) {
                case "-p":
                case "--module-path":
                    iterator.remove();
                    if (iterator.hasNext()) {
                        String argValue = iterator.next();
                        iterator.remove();
                        iterator.add("-Djdk.module.path=" + argValue);
                    }
                    break;
                case "--upgrade-module-path":
                    iterator.remove();
                    if (iterator.hasNext()) {
                        String argValue = iterator.next();
                        iterator.remove();
                        iterator.add("-Djdk.upgrade.module.path=" + argValue);
                    }
                    break;
                case "--add-reads":
                case "--add-exports":
                case "--add-opens":
                case "--add-modules":
                case "--limit-modules":
                case "--patch-module":
                case "--enable-native-access":
                case "--sun-misc-unsafe-memory-access":
                    iterator.remove();
                    if (iterator.hasNext()) {
                        String argValue = iterator.next();
                        iterator.remove();
                        iterator.add(arg + "=" + argValue);
                    }
                    break;
                case "-d32":
                case "-d64":
                case "-Xint":
                case "-XX:+UseTransparentHugePages":
                case "-XX:+UseLargePagesInMetaspace":
                case "-XX:+UseLargePages":
                    iterator.remove();
                    break;
                case "-cp":
                case "-classpath":
                case "--class-path":
                    iterator.remove();
                    if (iterator.hasNext()) {
                        iterator.next();
                        iterator.remove();
                    }
                    break;
                default:
                    if (arg.startsWith("--module-path=")) {
                        iterator.remove();
                        iterator.add("-Djdk.module.path=" + arg.substring("--module-path=".length()));
                    } else if (arg.startsWith("-p=")) {
                        iterator.remove();
                        iterator.add("-Djdk.module.path=" + arg.substring("-p=".length()));
                    } else if (arg.startsWith("--upgrade-module-path=")) {
                        iterator.remove();
                        iterator.add("-Djdk.upgrade.module.path=" + arg.substring("--upgrade-module-path=".length()));
                    } else if (arg.startsWith("-cp=") || arg.startsWith("-classpath=") || arg.startsWith("--class-path=") || arg.startsWith("-Djava.class.path=")) {
                        iterator.remove();
                    } else if (arg.startsWith("-Xms") || arg.startsWith("-Xmx") || arg.startsWith("-XX:ActiveProcessorCount")) {
                        iterator.remove();
                    } else if (!hasJavaAgent && arg.startsWith("-javaagent:")) {
                        hasJavaAgent = true;
                    }
            }
        }
        return hasJavaAgent;
    }

    private static void addx86SignalWorkaround(List<String> args) {
        if(Build.VERSION.SDK_INT != 23) return;
        if(Architecture.getDeviceArchitecture() != Architecture.ARCH_X86) return;
        // On Marshmallow x86, something related to signal handling is broken inside of ART/sigchain library
        // is broken, causing unclaimed signals to be sent into the sigchain. This drops the whole launcher into an abort.
        // Enabling -Xrs prevents the VM from sending those signals (
        args.add("-Xrs");
    }

    /**
     * Start the Java(tm) Virtual Machine.
     * @param runtime the Runtime that we're starting.
     * @param vmArgs the command line parameters for the virtual machine
     * @param classpathEntries the absolute path for each classpath entry
     * @param mainClass the application main class
     * @param applicationArgs the application arguments
     * @throws VMLoadException if an error occurred during VM loading
     */
    public static void startJvm(Runtime runtime, List<String> vmArgs, List<String> classpathEntries, String mainClass, List<String> applicationArgs) throws VMLoadException{
        if (NATIVE_LIB_DIR == null && Tools.APP_CONTEXT != null && Tools.APP_CONTEXT.getApplicationInfo() != null) {
            NATIVE_LIB_DIR = Tools.APP_CONTEXT.getApplicationInfo().nativeLibraryDir;
        }
        runtime = org.libre.launcher.utils.JREUtils.initJavaRuntime(runtime);
        if (runtime == null || runtime.name == null) {
            throw new VMLoadException("Unable to find a valid Java runtime", 0, -1);
        }
        File runtimeHomeDir = MultiRTUtils.getRuntimeHome(runtime.name);
        File vmPath = findVmPath(runtimeHomeDir, runtime.arch);
        if(vmPath == null) {
            throw new VMLoadException("Unable to find the Java VM", 0, -1);
        }

        JREUtils.prepareRuntimeLibraries(Tools.APP_CONTEXT, vmPath);

        AuthGuard.ensureInitialized();
        boolean hasJavaAgent = preprocessUserArgs(vmArgs);
        List<String> runtimeArgs = new ArrayList<>();
        if(getCacioJavaArgs(runtimeArgs, runtime.javaVersion)) hasJavaAgent = true;
        runtimeArgs.addAll(getJavaArgs(runtimeHomeDir.getAbsolutePath(), vmArgs));
        vmArgs.clear();


        runtimeArgs.add("-XX:ActiveProcessorCount=" + java.lang.Runtime.getRuntime().availableProcessors());
        addx86SignalWorkaround(runtimeArgs);
        StringBuilder classpathBuilder = new StringBuilder().append("-Djava.class.path=");
        boolean first = true;
        for(String entry : classpathEntries) {
            if(first) first = false;
            else classpathBuilder.append(':');
            classpathBuilder.append(entry);
        }
        Tools.maybeClearList(classpathEntries);
        runtimeArgs.add(classpathBuilder.toString());

        setImmutableEnvVars(runtimeHomeDir);
        relocateLdLibPath(vmPath, null);

        // Since this function never returns, under normal circumstances these strings will never be
        // freed. Move them to manually-managed memory and invalidate references here to reduce memory
        // footprint
        long javaArgsL = nativeTransferArguments(runtimeArgs.toArray(new String[0]));
        runtimeArgs.clear();

        long appArgsL = nativeTransferArguments(applicationArgs.toArray(new String[0]));
        Tools.maybeClearList(applicationArgs);

        if(javaArgsL == 0 || appArgsL == 0)
            throw new VMLoadException("Failed to transfer arguments", -1, -4);

        Logger.appendToLog("About to load JVM runtime " + runtime.name + " (Java " + runtime.javaVersion + ")");

        System.gc();

        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
        } catch (Throwable t) {
            Log.w("JavaRunner", "Could not elevate thread priority", t);
        }

        try {
            System.loadLibrary("freetype");
        } catch (UnsatisfiedLinkError e) {
            Log.e("JavaRunner", "Failed to preload freetype before nativeLoadJVM", e);
        }

        nativeLoadJVM(vmPath.getAbsolutePath(), javaArgsL, mainClass, appArgsL, hasJavaAgent);
    }

    public static native long nativeTransferArguments(String[] args);

    public static native boolean nativeLoadJVM(String vmPath, long javaArgsL, String mainClass, long appArgsL, boolean hasJavaAgents) throws VMLoadException;
    public static native void nativeSetupExit(Context context);
}
