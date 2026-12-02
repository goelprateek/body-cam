package mcs8.mdm;

public class PolicyManager {

    //*************************************************
    /* Mcs8  Control Interface                             */
    //*************************************************

    public static boolean getIrLedState() {
        throw new RuntimeException();
    }

    /**
     ** Turn infrared on/off
     * @param open whether to turn on or off
     *             true: turn on infrared
     *             false: turn off infrared
     */
    public static void irLedEnable(boolean open) {
        throw new RuntimeException();
    }

    /**
     * Turn the red and blue strobe lights on/off
     * @param open whether to turn on or off
     *             true: turn on the red and blue strobe lights
     *             false: turn off the red and blue strobe lights
     */
    public static void strobeLightEnable(boolean open) {
        throw new RuntimeException();
    }

    /**
     Turn the laser light on/off
     *
     * @param open whether to turn on or off
     *             true: turn on the laser light
     *             false: turn off the laser light
     * @return true: execution successful; false: execution failed
     */
    public static void laserLightEnabled(boolean open) {
        throw new RuntimeException();
    }

    /**
     * Turn the red LED on/off
     *
     * @param open whether to turn on or off
     *             true: turn on the red LED
     *             false: turn off the red LED
     */
    public static void redLightEnable(boolean open) {
        throw new RuntimeException();
    }

    /**
     ** Turn the blue LED on/off
     *
     * @param open whether to turn on or off
     *             true: turn on the blue LED
     *             false: turn off the blue LED
     */
    public static void blueLightEnable(boolean open) {
        throw new RuntimeException();
    }

    /**
       * Turn the green LED on/off
     *
     * @param open whether to turn on or off
     *             true: turn on the green LED
     *             false: turn off the green LED
     */
    public static void greenLightEnable(boolean open) {
        throw new RuntimeException();
    }

    /**
     * * Switch indicator LED
     *
     * @param open whether to switch
     *             true: turn on the indicator LED
     *             false: turn off the indicator LED
     */
    public static void pilotLampOpen(boolean open) {
        throw new RuntimeException();
    }

    /**
     * Switch IrCut
     *
     * @param open whether to switch
     *             true: turn on IrCut
     *             false: turn off IrCut
     */
    public static void irCutEnable(boolean open) {
        throw new RuntimeException();
    }

    /**
     *Get the current state of IrCut
     *
     * @return true: IrCut is on; false: IrCut is off
     */
    public static boolean getIrCutStatus() {
        throw new RuntimeException();
    }

    /**
     ** Switch the white light
     *
     * @param open whether to switch
     *             true: turn on IrCut
     *             false: turn off IrCut
     */
    public static void openFlash(boolean open) {
        throw new RuntimeException();
    }

    /**
     *  Get the airplane mode state
     * get airplane mode state
     *
     * @return true: On, false: Off
     */
    public static boolean getAirplaneModeState() {
        throw new RuntimeException();
    }

    /**
      * Turn airplane mode on or off
     * open or close airplane
     *
     * @param open whether to turn on
     */
    public static void openAirplaneMode(boolean open) {
        throw new RuntimeException();
    }

    /**
     ** Get the external SD card path
     *
     * @return External SD card path
     */
    public static String getExternalSDCard() {
        throw new RuntimeException();
    }

    /**
     ** Get the photosensitive value
     * @return : Photosensitive value
     */
    public static int getPhotosensitive() {
        throw new RuntimeException();
    }

    /**
     * Check whether the status bar can be pulled down
     *
     * @return Whether the status bar can be pulled down. true: can be pulled down, false: cannot be pulled down
     */
    public static boolean getStatusBarDropEnable() {
        throw new RuntimeException();
    }

    /**
    * Set whether the status bar can be pulled down
     *
     * @param enable true: can be pulled down, false: cannot be pulled down
     */
    public static void setStatusBarDropEnable(boolean enable) {
        throw new RuntimeException();
    }

    /**
     *  * Check if the notification bar is available
     *
     * @return Whether the notification bar is available. true: available, false: disabled
     */
    public static boolean getNotificationBarEnable() {
        throw new RuntimeException();
    }

    /**
          * Set whether the notification bar is available
     *
     * @param enable true: available, false: disabled
     */
    public static void setNotificationBarEnable(boolean enable) {
        throw new RuntimeException();
    }

    /**
      * Turn Nfc on or off
     *
     * @param open true: turn on, false: turn off
     */
    public static void openNfc(boolean open) {
        throw new RuntimeException();
    }

    /**
     * Set password
     *
     * @param password Password
     */
    public static void setPassword(String password) {
        throw new RuntimeException();
    }

    /**
  * Clear device password
     */
    public static void cleanPassword() {
        throw new RuntimeException();
    }

    /**
    * Set the USB disk status
     *
     * @param open true: open, false: close
     */
    public static void openUsbDisk(boolean open) {
        throw new RuntimeException();
    }

    /**
     * Get the status of the USB disk
     *
     * @retrun USB disk status true: open, false: closed
     */
    public static boolean getUsbDiskStatus() {
        throw new RuntimeException();
    }

    /**
      * Get the SN number
     *
     * @retrun SN number
     */
    public static String getDeviceSn() {
        throw new RuntimeException();
    }

    /**
    * Get the Imei number
     *
     * @retrun Imei number
     */
    public static String getDeviceImei() {
        throw new RuntimeException();
    }

    /**
     * Silent installation of the application
     *
     * @param pathToAPK The complete path of the APK file.
     * @return Returns true if successful; returns false if failed.
     */
    public static boolean installPackage(String pathToAPK) {
        throw new RuntimeException();
    }

    /**
     * Silent uninstallation of the application
     *
     * @param appPackageName Application package name
     * @return Returns true if successful; returns false if failed.
     */
    public static boolean uninstallPackage(String appPackageName) {
        throw new RuntimeException();
    }

    /**
     * Modify local date and time control
     *
     * @param millis The time value (in milliseconds) starting from 1970.1.1 00:00:00
     * @return Returns true if successful; returns false if failed
     */
    public static boolean setSysTime(long millis) {
        throw new RuntimeException();
    }

    /**
     * Terminal restart control
     *
     * @return Returns true if successful; returns false if failed
     */
    public static boolean rebootDevice() {
        throw new RuntimeException();
    }

    /**
     * Terminal shutdown control
     *
     * @return Returns true if successful; returns false if failed
     */
    public static boolean shutdownDevice() {
        throw new RuntimeException();
    }

}
