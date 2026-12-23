package dev.idroid.panel;
final class TorchLink {
    interface CameraTorch { void set(boolean on); }
    static void cameraStreaming(String id, CameraTorch torch) {}
    static void cameraClosed(CameraTorch torch) {}
    static void cameraTorchSet(CameraTorch torch, boolean on) {}
}
