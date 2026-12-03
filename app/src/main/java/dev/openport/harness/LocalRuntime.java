package dev.openport.harness;

import android.content.Context;
import android.os.Build;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Uses the original bundled Alpine/PRoot assets, without requiring the external Termux app. */
public final class LocalRuntime {
  private final Context context;
  private final Workspace workspace;
  private final File rootfs, temp;

  public LocalRuntime(Context context, Workspace workspace) {
    this.context = context.getApplicationContext();
    this.workspace = workspace;
    rootfs = new File(context.getFilesDir(), "harness-alpine-rootfs");
    temp = new File(context.getCacheDir(), "harness-proot");
  }

  public boolean installed() {
    return new File(rootfs, ".openport-ready").isFile();
  }

  public synchronized void install() throws Exception {
    if (installed()) return;
    String arch;
    switch (Build.SUPPORTED_ABIS[0]) {
      case "arm64-v8a":
        arch = "aarch64";
        break;
      case "armeabi-v7a":
        arch = "armv7";
        break;
      case "x86_64":
        arch = "x86_64";
        break;
      default:
        throw new IOException("ABI não suportada: " + Build.SUPPORTED_ABIS[0]);
    }
    File staging = new File(context.getFilesDir(), "harness-alpine-staging");
    deleteTree(staging);
    try {
      try (InputStream in =
          context.getAssets().open("alpine/alpine-minirootfs-3.24.4-" + arch + ".tgz")) {
        RootfsInstaller.extract(in, staging);
      }
      Files.createDirectories(new File(staging, "workspace").toPath());
      Files.createDirectories(new File(staging, "tmp").toPath());
      Files.createDirectories(new File(staging, "root").toPath());
      Files.write(
          new File(staging, "etc/resolv.conf").toPath(),
          "nameserver 1.1.1.1\nnameserver 8.8.8.8\n".getBytes(StandardCharsets.UTF_8));
      deleteTree(rootfs);
      if (!staging.renameTo(rootfs))
        throw new IOException("Não foi possível concluir a instalação.");
      // Smoke check is mandatory before marking the installation usable.
      String test =
          ProcessRunner.run(alpine(new String[] {"/bin/sh", "-c", "printf OPENPORT_OK"}), 15);
      if (!test.startsWith("exit=0\n") || !test.contains("OPENPORT_OK"))
        throw new IOException("PRoot indisponível neste Android: " + test);
      Files.write(new File(rootfs, ".openport-ready").toPath(), new byte[] {1});
    } catch (Exception e) {
      deleteTree(staging);
      throw e;
    }
  }

  private static void deleteTree(File directory) throws IOException {
    if (!directory.exists()) return;
    try (java.util.stream.Stream<Path> walk = Files.walk(directory.toPath())) {
      for (Path path : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator)
        Files.deleteIfExists(path);
    }
  }

  public ProcessBuilder command(String command, boolean alpine) throws IOException {
    if (alpine) {
      if (!installed()) throw new IOException("Instale e valide Alpine primeiro na aba Terminal.");
      return alpine(new String[] {"/bin/sh", "-lc", command});
    }
    return androidShell(new String[] {"/system/bin/sh", "-c", command});
  }

  public ProcessBuilder interactive(boolean alpine) throws IOException {
    if (alpine) {
      if (!installed()) throw new IOException("Instale Alpine primeiro.");
      return alpine(new String[] {"/bin/sh", "-i"});
    }
    return androidShell(new String[] {"/system/bin/sh", "-i"});
  }

  private ProcessBuilder androidShell(String[] command) {
    ProcessBuilder builder = new ProcessBuilder(command).directory(workspace.root);
    builder.environment().put("HOME", workspace.root.getAbsolutePath());
    builder.environment().put("TMPDIR", context.getCacheDir().getAbsolutePath());
    builder.environment().put("TERM", "dumb");
    return builder;
  }

  private ProcessBuilder alpine(String[] command) throws IOException {
    File nativeDir = new File(context.getApplicationInfo().nativeLibraryDir);
    File proot = new File(nativeDir, "libproot.so"),
        loader = new File(nativeDir, "libproot_loader.so");
    if (!proot.canExecute() || !loader.isFile())
      throw new IOException("Bibliotecas PRoot não extraídas pelo Android.");
    Files.createDirectories(temp.toPath());
    List<String> args =
        new ArrayList<>(
            Arrays.asList(
                proot.getAbsolutePath(),
                "--kill-on-exit",
                "--link2symlink",
                "-0",
                "-r",
                rootfs.getAbsolutePath(),
                "-b",
                "/dev",
                "-b",
                "/proc",
                "-b",
                workspace.root.getAbsolutePath() + ":/workspace",
                "-w",
                "/workspace"));
    args.addAll(Arrays.asList(command));
    ProcessBuilder builder = new ProcessBuilder(args).directory(workspace.root);
    Map<String, String> env = builder.environment();
    env.remove("LD_PRELOAD");
    env.put("PROOT_LOADER", loader.getAbsolutePath());
    env.put("PROOT_TMP_DIR", temp.getAbsolutePath());
    env.put("HOME", "/root");
    env.put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
    env.put("TERM", "dumb");
    env.put("LANG", "C.UTF-8");
    return builder;
  }
}
