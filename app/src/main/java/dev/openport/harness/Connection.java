package dev.openport.harness;

import java.net.URL;

/** m1.C0567A / g2, renamed and made explicit. Base URL includes the provider's API version. */
public final class Connection {
  public enum Wire {
    OPENAI,
    ANTHROPIC,
    GEMINI
  }

  public final Wire wire;
  public final String base, model, key;

  public Connection(Wire wire, String base, String model, String key) {
    this.wire = wire;
    this.base = base.replaceAll("/+$", "");
    this.model = model;
    this.key = key;
  }

  public void validate() throws Exception {
    URL url = new URL(base);
    if (!url.getProtocol().equals("https")
        || url.getHost().isEmpty()
        || url.getUserInfo() != null
        || url.getQuery() != null
        || url.getRef() != null)
      throw new IllegalArgumentException(
          "A URL da API deve usar HTTPS, sem credenciais, query ou fragmento.");
    if (model.trim().isEmpty() || key.trim().isEmpty())
      throw new IllegalArgumentException("Configure o modelo e a chave da API.");
    if (wire == Wire.GEMINI && !model.matches("[a-zA-Z0-9._-]+"))
      throw new IllegalArgumentException("Modelo Gemini inválido.");
  }

  @Override
  public String toString() {
    return wire + " / " + model;
  } // never includes the key
}
