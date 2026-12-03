package dev.openport.harness;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Recovered from m1.i2: relative paths only, canonical containment, bounded UTF-8, atomic writes.
 */
public final class Workspace {
  public static final int MAX_FILE = 512 * 1024;
  final File root;

  public Workspace(File root) throws IOException {
    this.root = root.getCanonicalFile();
    if (!this.root.isDirectory() && !this.root.mkdirs())
      throw new IOException("Não foi possível criar a pasta.");
  }

  public File resolve(String path) throws IOException {
    if (path.indexOf('\0') >= 0 || new File(path).isAbsolute())
      throw new IOException("Use um caminho relativo.");
    File target = new File(root, path).getCanonicalFile();
    if (!target.equals(root) && !target.toPath().startsWith(root.toPath()))
      throw new IOException("Caminho fora da pasta de trabalho.");
    return target;
  }

  public String read(String path) throws IOException {
    File file = resolve(path);
    if (file.isDirectory()) return String.join("\n", Objects.requireNonNull(file.list()));
    if (!file.isFile() || file.length() > MAX_FILE)
      throw new IOException("Arquivo inexistente ou maior que 512 KiB.");
    String text =
        StandardCharsets.UTF_8
            .newDecoder()
            .decode(java.nio.ByteBuffer.wrap(Files.readAllBytes(file.toPath())))
            .toString();
    if (text.indexOf('\0') >= 0) throw new IOException("Arquivo binário.");
    return text;
  }

  public void write(String path, String text) throws IOException {
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    if (bytes.length > MAX_FILE) throw new IOException("Texto maior que 512 KiB.");
    File file = resolve(path);
    if (file.equals(root) || file.isDirectory()) throw new IOException("Informe um arquivo.");
    Files.createDirectories(file.toPath().getParent());
    Path temp = Files.createTempFile(file.toPath().getParent(), ".openport-", ".tmp");
    try {
      Files.write(temp, bytes);
      Files.move(
          temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  public void edit(String path, String oldText, String newText, boolean all) throws IOException {
    String text = read(path);
    int start = text.indexOf(oldText);
    if (oldText.isEmpty()
        || start < 0
        || (!all && text.indexOf(oldText, start + oldText.length()) >= 0))
      throw new IOException(
          "O trecho deve existir e ser único; use replaceAll para múltiplas ocorrências.");
    write(
        path,
        all
            ? text.replace(oldText, newText)
            : text.substring(0, start) + newText + text.substring(start + oldText.length()));
  }

  public List<String> files(String path) throws IOException {
    List<String> found = new ArrayList<>();
    try (Stream<Path> stream = Files.walk(resolve(path).toPath(), 24)) {
      Iterator<Path> it = stream.iterator();
      while (it.hasNext() && found.size() < 10000) {
        Path entry = it.next();
        if (Files.isRegularFile(entry) && !Files.isSymbolicLink(entry))
          found.add(root.toPath().relativize(entry).toString());
      }
    }
    Collections.sort(found);
    return found;
  }

  public String glob(String pattern, String path) throws IOException {
    java.nio.file.PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + pattern);
    List<String> result = new ArrayList<>();
    for (String file : files(path)) {
      if (matcher.matches(Paths.get(file))
          || (pattern.startsWith("**/")
              && FileSystems.getDefault()
                  .getPathMatcher("glob:" + pattern.substring(3))
                  .matches(Paths.get(file)))) result.add(file);
      if (result.size() >= 200) break;
    }
    return String.join("\n", result);
  }

  public String grep(String expression, String path, boolean literal, boolean sensitive)
      throws IOException {
    Pattern pattern =
        Pattern.compile(
            literal ? Pattern.quote(expression) : expression,
            sensitive ? 0 : Pattern.CASE_INSENSITIVE);
    StringBuilder result = new StringBuilder();
    int matches = 0;
    for (String file : files(path)) {
      String text;
      try {
        text = read(file);
      } catch (IOException ignored) {
        continue;
      }
      String[] lines = text.split("\n", -1);
      for (int i = 0; i < lines.length; i++)
        if (pattern.matcher(lines[i]).find()) {
          result
              .append(file)
              .append(':')
              .append(i + 1)
              .append(':')
              .append(lines[i], 0, Math.min(lines[i].length(), 500))
              .append('\n');
          if (++matches >= 200) return result + "\n[limite de 200 resultados]";
        }
    }
    return result.toString();
  }
}
