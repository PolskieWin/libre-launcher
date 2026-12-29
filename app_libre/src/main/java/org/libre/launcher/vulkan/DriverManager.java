package org.libre.launcher.vulkan;

import android.os.Build;
import android.util.Log;

import org.libre.launcher.Architecture;
import org.libre.launcher.Tools;
import org.libre.launcher.prefs.LauncherPreferences;
import org.libre.launcher.utils.FileUtils;
import org.libre.launcher.utils.JSONUtils;
import org.libre.launcher.utils.ZipUtils;
import org.libre.launcher.vulkan.driver.AdrenoDriver;
import org.libre.launcher.vulkan.driver.BuiltinDriver;
import org.libre.launcher.vulkan.driver.DisplayDriver;
import org.libre.launcher.vulkan.driver.Driver;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * AdrenoTools driver package manager
 */
public class DriverManager {
    private static final String METADATA_FILENAME = "meta.json";
    public static final String TAG = "DriverManager";
    public static final BuiltinDriver DEFAULT_DRIVER = new BuiltinDriver();
    // Must be in the exec place, /sdcard/... is noexec
    public static File getPackagesPath() {
        return new File(Tools.DIR_DATA != null ? Tools.DIR_DATA : "", "vulkan-drivers");
    }
    private static Boolean supported = null;
    private DriverManager() {}
    /**
     * Checks if DriverManager i.e. custom drivers are supported on the current device
     * @return True if requirements are met, false otherwise
     */
    public static boolean isSupportedByDevice(){
        return supported == null ?
                // Custom drivers are viable only on API 28+
                (supported = Build.VERSION.SDK_INT >= 28)
                : supported;
    }

    /**
     * Loads and returns a preferred driver. Returns a default driver if there is no preferred driver or it has failed loading
     * @return A driver
     */
    public static Driver getPreferredDriver() {
        Driver driver = LauncherPreferences.PREF_VULKAN_DRIVER == null ? DEFAULT_DRIVER : loadDriver(LauncherPreferences.PREF_VULKAN_DRIVER);
        if(driver == null) {
            Log.e(TAG, "Failed to load preferred driver package " + LauncherPreferences.PREF_VULKAN_DRIVER);
            return DEFAULT_DRIVER;
        }
        return driver;
    }

    public static Driver getDriver(String hash) {
        if(hash == null || "builtin".equals(hash)) return DEFAULT_DRIVER;
        Driver driver = loadDriver(hash);
        return driver != null ? driver : DEFAULT_DRIVER;
    }

    /**
     * Checks if the provided driver is selected as the default/preferred
     * @param driver A driver to check
     * @return True if the provided driver is used
     */
    public static boolean isPreferredDriver(Driver driver){
        String pkg = getPreferredDriverHash();
        // selected default package
        if(pkg == null && (driver == null || driver instanceof BuiltinDriver))
            return true;
        if(pkg != null && driver != null) {
            return pkg.equals(driver.getHash());
        }
        return false;
    }

    /**
     * Gets the hash string of a preferred driver
     * @return A hash
     */
    public static String getPreferredDriverHash() {
        return LauncherPreferences.PREF_VULKAN_DRIVER;
    }

    /**
     * Gets an absolute path to the Vulkan library of the preferred driver
     * @return A path
     */
    public static String getPreferredDriverLibraryPath(){
        Driver driver = getPreferredDriver();
        if(driver instanceof BuiltinDriver) {
            String mainLib = driver.getMainLibrary();
            if (mainLib == null) return null;
            File root = BuiltinDriver.getDriverRoot();
            if (root != null) {
                File addonLib = new File(root, mainLib);
                if (addonLib.isFile() && addonLib.canRead()) {
                    return addonLib.getAbsolutePath();
                }
            }
            return mainLib;
        }
        File path = new File(getPackagesPath(),  (driver.getHash() + "/" + driver.getMainLibrary()));
        if(path.exists()) return path.getAbsolutePath();

        // Invalid driver
        Log.e(TAG, "Unable to resolve Vulkan library: path " + path.getAbsolutePath() + " is not a file or does not exist");
        return DEFAULT_DRIVER.getMainLibrary();
    }

    /**
     * Gets an absolute path to the root directory of the preferred driver
     * @return A path
     */
    public static String getPreferredDriverRootPath(){
        Driver driver = getPreferredDriver();
        File root = getDriverRoot(driver);
        return root != null ? root.getAbsolutePath() : null;
    }

    /**
     * Sets the preferred driver
     * @param driver A driver to set
     */
    public static void setPreferredDriver(Driver driver){
        if(driver == null || driver instanceof BuiltinDriver) driver = DEFAULT_DRIVER;
        LauncherPreferences.PREF_VULKAN_DRIVER = driver.getHash(); // Builtin will return null
        LauncherPreferences.DEFAULT_PREF.edit().putString("customVulkanDriver", LauncherPreferences.PREF_VULKAN_DRIVER).apply();
    }

    public static File getDriverRoot(Driver driver) {
        if(driver == null || driver instanceof BuiltinDriver) return BuiltinDriver.getDriverRoot();
        String hash = driver.getHash();
        if(hash == null || hash.isEmpty()) return null;
        File root = new File(getPackagesPath(), hash);
        if(root.exists() && root.isDirectory()) return root;
        else return null;
    }

    private static boolean ensureRootExists(){
        File packagesPath = getPackagesPath();
        if(!packagesPath.exists())
            return packagesPath.mkdirs();
        return true;
    }

    /**
     * Gets a list of hashes of the drivers that are installed in the driver path
     * @return A list of hashes
     */
    public static List<String> getDriverPaths(){
        File packagesPath = getPackagesPath();
        if(!packagesPath.exists())
            return Collections.emptyList();
        List<String> packages = new ArrayList<>();
        File[] dirs = packagesPath.listFiles(File::isDirectory);
        if(dirs == null)
            return Collections.emptyList();
        for(File dir : dirs) {
            if(!new File(dir, METADATA_FILENAME).exists())
                continue;
            packages.add(dir.getName());
        }
        return packages;
    }

    /**
     * Gets a list of the installed drivers + the default (built-in) driver
     * @return A list of drivers
     */
    public static List<Driver> getDrivers(){
        List<Driver> drivers = new ArrayList<>();
        drivers.add(DEFAULT_DRIVER);
        File packagesPath = getPackagesPath();
        if(!packagesPath.exists())
            return drivers;
        // I'm not sure how heavy is this crap
        File[] dirs = packagesPath.listFiles(File::isDirectory);
        if(dirs == null)
            return drivers;
        for(File dir : dirs) {
            File metadata = new File(dir, METADATA_FILENAME);
            if(!metadata.exists())
                continue;
            AdrenoDriver driver = AdrenoDriver.fromJson(metadata);
            if(driver != null)
                drivers.add(driver);
        }
        return drivers;
    }

    /**
     * Checks if the driver installed
     * @param hash A hash of the driver
     * @return True if the driver is installed
     */
    public static boolean driverExists(String hash){
        File packagesPath = getPackagesPath();
        return packagesPath.exists() && new File(packagesPath, hash + "/" + METADATA_FILENAME).exists();
    }

    /**
     * Loads a driver from the installed path
     * @param hash A driver hash
     * @return Driver if the load succeeded, null otherwise
     */
    public static AdrenoDriver loadDriver(String hash) {
        File metadata = new File(getPackagesPath(), hash + "/" + METADATA_FILENAME);
        if (!metadata.exists())
            return null;
        return AdrenoDriver.fromJson(metadata);
    }

    public static DisplayDriver loadDisplayDriver(String hash) {
        File metadata = new File(getPackagesPath(), hash + "/" + METADATA_FILENAME);
        if (!metadata.exists()) return null;
        try {
            return JSONUtils.readFromFile(metadata, DisplayDriver.class);
        } catch (IOException e) {
            Log.i(TAG, "Failed to read metadata from " + metadata.getAbsolutePath() + "!");
            return null;
        }
    }

    private static boolean hasValidLibraryName(AdrenoDriver driver) {
        return driver != null
                && driver.libraryName != null
                && !driver.libraryName.trim().isEmpty();
    }

    private static boolean zipContainsLibrary(ZipFile zf, String libraryName) {
        if (zf == null || libraryName == null || libraryName.trim().isEmpty()) return false;
        String lib = libraryName.trim();
        if (zf.getEntry(lib) != null) return true;
        if (zf.getEntry("./" + lib) != null) return true;
        return false;
    }

    /**
     * Checks if the driver package is valid by path. Verifies zip consistency, metadata presence,
     * non-empty libraryName, and that the declared {@code .so} exists in the archive.
     * @param path A path to a driver package
     * @return true if the provided zip file is a valid package
     */
    public static boolean validateDriver(File path){
        try(ZipFile zf = new ZipFile(path)){
            AdrenoDriver driver = AdrenoDriver.fromJson(ZipUtils.getEntryStream(zf, METADATA_FILENAME));
            return hasValidLibraryName(driver) && zipContainsLibrary(zf, driver.libraryName);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Checks if the driver package is valid in the provided input stream. The only things checked are zip file consistency and metadata file presence.
     * Might be slow because it searches the whole stream for metadata
     * @param stream An input stream containing a zip data
     * @return driver hash if valid or null if invalid
     */
    public static String validateDriver(InputStream stream){
        ZipInputStream zip = new ZipInputStream(stream);
        try{
            ZipEntry entry;
            do {
                entry = zip.getNextEntry();
            } while(entry != null && !entry.getName().equals(METADATA_FILENAME));
            AdrenoDriver driver;
            if(entry == null || (driver = AdrenoDriver.fromJson(zip)) == null || !hasValidLibraryName(driver)) return null;
            return driver.getHash();
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Install a driver from the provided path
     * @param path A path to a driver package
     * @param overwrite Whether the driver should be overwritten if it has the same hash. Will return null if the driver exists and overwrite is not requested
     * @return A driver if the install succeeded, null otherwise
     */
    public static AdrenoDriver installDriver(File path, boolean overwrite){
        ensureRootExists();
        try(ZipFile zf = new ZipFile(path)){
            AdrenoDriver driver = AdrenoDriver.fromJson(ZipUtils.getEntryStream(zf, METADATA_FILENAME));
            if (!hasValidLibraryName(driver) || !zipContainsLibrary(zf, driver.libraryName)) {
                Log.e(TAG, "Driver package missing valid libraryName or .so entry at " + path.getAbsolutePath());
                return null;
            }
            String hash = driver.getHash();
            if(driverExists(hash)){
                if(!overwrite) {
                    Log.w(TAG, "Driver package already installed and overwrite is not requested");
                    return null;
                }
                else {
                    removeDriver(hash);
                }
            }
            File installPath = new File(getPackagesPath(), hash);
            ZipUtils.zipExtract(zf, "", installPath);
            Log.i(TAG, "Installed driver package " + driver.getName() + " into " + installPath.getAbsolutePath());
            return driver;
        } catch (Exception e) {
            Log.e(TAG, "Malformed driver package file at " + path.getAbsolutePath());
            return null;
        }
    }

    static void installDriverContent(String hash, InputStream is, boolean overwrite) throws IOException {
        ensureRootExists();
        try(ZipInputStream zis = new ZipInputStream(is)){
            if(driverExists(hash)){
                if(!overwrite) {
                    Log.w(TAG, "Driver package already installed and overwrite is not requested");
                    return;
                }
                else {
                    removeDriver(hash);
                }
            }
            File installPath = new File(getPackagesPath(), hash);
            FileUtils.ensureDirectory(installPath);
            ZipUtils.zipStreamExtract(zis, installPath);
            AdrenoDriver driver = loadDriver(hash);
            if (!hasValidLibraryName(driver) || !new File(installPath, driver.libraryName.trim()).isFile()) {
                org.apache.commons.io.FileUtils.deleteDirectory(installPath);
                throw new IOException("Driver package missing declared library");
            }
            Log.i(TAG, "Installed driver package " + hash + " into " + installPath.getAbsolutePath());
        }
    }

    /**
     * Removes a driver by its name (hash)
     * @param name A driver hash
     * @return true if the remove succeeded, false otherwise
     */
    public static boolean removeDriver(String name) {
        File packagesPath = getPackagesPath();
        if(!packagesPath.exists())
            return false;
        File path = new File(packagesPath, name);
        if (!path.isDirectory())
            return false;
        try {
            org.apache.commons.io.FileUtils.deleteDirectory(path);
            if (name != null && name.equals(getPreferredDriverHash())) {
                setPreferredDriver(null);
            }
            return true;
        } catch (IOException e) {
            Log.e(TAG, "Unable to remove driver package " + name);
            return false;
        }
    }
}