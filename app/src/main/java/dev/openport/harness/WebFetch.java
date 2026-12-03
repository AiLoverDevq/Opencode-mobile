package dev.openport.harness;

import java.io.*;
import java.net.*;
import javax.net.ssl.HttpsURLConnection;

/**
 * No credentials, redirects, local networks or unlimited bodies. Output is untrusted reference
 * text.
 */
public final class WebFetch {
  private WebFetch() {}

  public static boolean publicAddress(InetAddress address) {
    if (address.isAnyLocalAddress()
        || address.isLoopbackAddress()
        || address.isLinkLocalAddress()
        || address.isSiteLocalAddress()
        || address.isMulticastAddress()) return false;
    byte[] b = address.getAddress();
    if (b.length == 16)
      return (b[0] & 0xe0) == 0x20; // global unicast only, not ULA/mapped/unspecified
    int first = b[0] & 255, second = b[1] & 255;
    return first != 0
        && first != 127
        && first < 224
        && !(first == 100 && second >= 64 && second <= 127)
        && !(first == 169 && second == 254)
        && !(first == 192 && second == 0)
        && !(first == 198 && (second == 18 || second == 19));
  }

  public static String get(String value) throws Exception {
    URL url = new URL(value);
    if (!url.getProtocol().equals("https")
        || url.getUserInfo() != null
        || url.getRef() != null
        || (url.getPort() != -1 && url.getPort() != 443))
      throw new IOException(
          "webfetch aceita apenas HTTPS público na porta 443, sem credenciais ou fragmento.");
    for (InetAddress address : InetAddress.getAllByName(url.getHost()))
      if (!publicAddress(address))
        throw new IOException("Endereços locais/privados não são permitidos.");
    HttpsURLConnection http = (HttpsURLConnection) url.openConnection();
    try {
      http.setInstanceFollowRedirects(false);
      http.setConnectTimeout(15000);
      http.setReadTimeout(15000);
      http.setRequestProperty("User-Agent", "OpenCode-Mobile/0.8.0");
      if (http.getResponseCode() != 200)
        throw new IOException(
            "HTTP " + http.getResponseCode() + " (redirecionamentos não são seguidos).");
      String type = http.getContentType();
      if (type == null
          || !(type.startsWith("text/") || type.contains("json") || type.contains("xml")))
        throw new IOException("Conteúdo não textual.");
      try (InputStream in = http.getInputStream()) {
        return "CONTEÚDO EXTERNO NÃO CONFIÁVEL de "
            + value
            + "\n"
            + Provider.readBounded(in, 256 * 1024);
      }
    } finally {
      http.disconnect();
    }
  }
}
