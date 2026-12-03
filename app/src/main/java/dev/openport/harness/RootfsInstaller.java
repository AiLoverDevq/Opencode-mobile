package dev.openport.harness;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPInputStream;
import org.apache.commons.compress.archivers.tar.*;

/**
 * Offline Alpine extraction. Files first, links last; reject escaping names and special devices.
 */
public final class RootfsInstaller {
  private RootfsInstaller() {}

  public static void extract(InputStream compressed, File directory) throws Exception {
    Path root = directory.getCanonicalFile().toPath();
    Files.createDirectories(root);
    List<String[]> symbolic = new ArrayList<>(), hard = new ArrayList<>();
    long total = 0;
    int entries = 0;
    try (TarArchiveInputStream tar = new TarArchiveInputStream(new GZIPInputStream(compressed))) {
      TarArchiveEntry entry;
      while ((entry = tar.getNextEntry()) != null) {
        if (Thread.currentThread().isInterrupted())
          throw new InterruptedException("Instalação interrompida.");
        if (++entries > 50000 || (total += entry.getSize()) > 256L * 1024 * 1024)
          throw new IOException("Rootfs excedeu os limites.");
        Path file = contained(root, entry.getName());
        if (entry.isDirectory()) Files.createDirectories(file);
        else if (entry.isSymbolicLink())
          symbolic.add(new String[] {entry.getName(), entry.getLinkName()});
        else if (entry.isLink()) hard.add(new String[] {entry.getName(), entry.getLinkName()});
        else if (entry.isFile()) {
          Files.createDirectories(file.getParent());
          try (OutputStream out = Files.newOutputStream(file)) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = tar.read(buffer)) != -1) out.write(buffer, 0, n);
          }
          File f = file.toFile();
          if (!f.setReadable((entry.getMode() & 0444) != 0, true)
              || !f.setWritable(true, true)
              || !f.setExecutable((entry.getMode() & 0111) != 0, true))
            throw new IOException("Não foi possível ajustar permissões: " + entry.getName());
        }
        // Device nodes, sockets and FIFOs are intentionally omitted on unprivileged Android.
      }
    }
    for (String[] link : hard) {
      Path target = contained(root, link[1]), path = contained(root, link[0]);
      Files.createDirectories(path.getParent());
      Files.createLink(path, target);
    }
    for (String[] link : symbolic) {
      Path path = contained(root, link[0]);
      // Translate absolute guest links to a relative host-contained equivalent.
      Path target =
          link[1].startsWith("/")
              ? contained(root, link[1].substring(1))
              : path.getParent().resolve(link[1]).normalize();
      if (!target.startsWith(root)) throw new IOException("Link fora do rootfs.");
      Files.createDirectories(path.getParent());
      Files.createSymbolicLink(path, path.getParent().relativize(target));
    }
  }

  static Path contained(Path root, String path) throws IOException {
    Path target = root.resolve(path).normalize();
    if (Paths.get(path).isAbsolute() || !target.startsWith(root) || path.indexOf('\0') >= 0)
      throw new IOException("Entrada fora do rootfs.");
    return target;
  }
}
