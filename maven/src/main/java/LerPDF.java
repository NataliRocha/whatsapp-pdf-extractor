import java.time.Duration;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.io.*;
import java.util.*;
import java.util.regex.*;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.interactions.Actions;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;

/**
 * LerPDF — Monitora grupo do WhatsApp Web, baixa PDFs automaticamente,
 * extrai Nome / Idade / ID do Pedido de cada arquivo e gera um relatório HTML.
 *
 * Dependências Maven (pom.xml):
 *   - org.apache.pdfbox : pdfbox : 3.0.2
 *   - org.seleniumhq.selenium : selenium-java : 4.x
 */
public class LerPDF {

    // ── Configurações ─────────────────────────────────────────────────────────
    private static final String NOME_GRUPO     = "Meu Grupo";
    private static final int    TIMEOUT_SEG    = 120;
    private static final int    INTERVALO_MS   = 3_000;
    private static final String PASTA_DOWNLOAD = System.getProperty("user.home") + "\\Downloads";
    private static final String PERFIL_DIR     = System.getProperty("user.home") + "\\selenium-whatsapp-perfil";
    private static final String HTML_SAIDA     = System.getProperty("user.home") + "\\Downloads\\relatorio_pedidos.html";

    private static final Set<String>    JA_PROCESSADOS = new HashSet<>();
    private static final List<Registro> REGISTROS      = new ArrayList<>();

    // ── Entidade ──────────────────────────────────────────────────────────────
    record Registro(String arquivo, String nome, String idade, String idPedido) {}

    // ═════════════════════════════════════════════════════════════════════════
    public static void main(String[] args) throws InterruptedException {

        System.setProperty("webdriver.chrome.silentOutput", "true");
        Logger.getLogger("org.openqa.selenium").setLevel(Level.OFF);

        Map<String, Object> prefs = new HashMap<>();
        prefs.put("download.default_directory",         PASTA_DOWNLOAD);
        prefs.put("download.prompt_for_download",       false);
        prefs.put("plugins.always_open_pdf_externally", true);

        ChromeOptions options = new ChromeOptions();
        options.setExperimentalOption("prefs", prefs);
        options.addArguments(
                "--user-data-dir=" + PERFIL_DIR,
                "--disable-dev-shm-usage",
                "--no-sandbox",
                "--remote-allow-origins=*",
                "--start-maximized",
                "--no-first-run",
                "--disable-extensions",
                "--disable-popup-blocking",
                "--log-level=3"
        );

        WebDriver     driver  = new ChromeDriver(options);
        WebDriverWait wait    = new WebDriverWait(driver, Duration.ofSeconds(TIMEOUT_SEG));
        Actions       actions = new Actions(driver);

        try {
            driver.get("https://web.whatsapp.com");
            System.out.println("Abrindo WhatsApp Web...");
            System.out.println("============================================");
            System.out.println("  Escaneie o QR Code no Chrome que abriu.  ");
            System.out.println("  Aguardando login por ate 5 minutos...     ");
            System.out.println("============================================");

            new WebDriverWait(driver, Duration.ofSeconds(300))
                    .until(ExpectedConditions.visibilityOfElementLocated(By.id("pane-side")));
            System.out.println("WhatsApp carregado!\n");

            abrirGrupo(driver, wait, NOME_GRUPO);
            System.out.println("Monitorando mensagens... (Ctrl+C para parar)\n");

            while (true) {
                try {
                    verificarNovasMensagens(driver, actions, wait);
                } catch (Exception e) {
                    System.out.println("[AVISO] " + e.getMessage());
                    try { abrirGrupo(driver, wait, NOME_GRUPO); } catch (Exception ignored) {}
                }
                Thread.sleep(INTERVALO_MS);
            }

        } catch (Exception e) {
            System.out.println("\nERRO FATAL:");
            e.printStackTrace();
        } finally {
            driver.quit();
        }
    }

    // =========================================================================
    // WHATSAPP — Abre o grupo
    // =========================================================================
    private static void abrirGrupo(WebDriver driver, WebDriverWait wait, String nomeGrupo)
            throws InterruptedException {

        WebElement busca = wait.until(
                ExpectedConditions.elementToBeClickable(By.cssSelector("input[data-tab='3']")));
        busca.click();
        busca.clear();
        busca.sendKeys(nomeGrupo);

        wait.until(ExpectedConditions.elementToBeClickable(
                By.xpath("//span[@title='" + nomeGrupo + "']"))).click();

        System.out.println("Grupo \"" + nomeGrupo + "\" aberto!");
        wait.until(ExpectedConditions.visibilityOfElementLocated(By.cssSelector("div[data-tab='8']")));
        Thread.sleep(1_500);
    }

    // =========================================================================
    // WHATSAPP — Verifica novas mensagens com PDF
    // =========================================================================
    private static void verificarNovasMensagens(WebDriver driver, Actions actions, WebDriverWait wait)
            throws InterruptedException {

        List<WebElement> mensagens = driver.findElements(
                By.cssSelector("div.message-in, div.message-out"));
        if (mensagens.isEmpty()) return;

        List<WebElement> mensagensPDF = new ArrayList<>();
        for (WebElement msg : mensagens) {
            if (!msg.findElements(By.cssSelector("div[data-testid='document-thumb']")).isEmpty())
                mensagensPDF.add(msg);
        }
        if (mensagensPDF.isEmpty()) return;

        // Coleta nomes de todos os PDFs visiveis na conversa
        List<String> nomesPDF = new ArrayList<>();
        for (WebElement msg : mensagensPDF) {
            String nome = "desconhecido";
            try {
                nome = msg.findElement(By.cssSelector("span[dir='auto']._ao3e")).getText();
            } catch (Exception ignored) {}
            nomesPDF.add(nome);
        }

        // Processa os que ja existem na pasta mas ainda nao foram extraidos
        for (String nome : nomesPDF) {
            if (jaExiste(nome, PASTA_DOWNLOAD)) {
                processarSeNecessario(nome);
            }
        }

        // Encontra o primeiro (mais recente) que ainda NAO foi baixado
        for (int i = mensagensPDF.size() - 1; i >= 0; i--) {
            String nomeArquivo = nomesPDF.get(i);

            // Ja esta na pasta ou ja foi processado — pula
            if (jaExiste(nomeArquivo, PASTA_DOWNLOAD) ||
                    JA_PROCESSADOS.contains(nomeArquivo.toLowerCase())) {
                continue;
            }

            System.out.println("[" + agora() + "] PDF pendente: " + nomeArquivo);
            List<WebElement> thumbs = mensagensPDF.get(i).findElements(
                    By.cssSelector("div[data-testid='document-thumb']"));
            boolean sucesso = baixarPDF(driver, actions, mensagensPDF.get(i), thumbs.get(0));

            if (sucesso) {
                System.out.println("  -> Download concluido!");
                Thread.sleep(1_500);
                processarSeNecessario(nomeArquivo);
            } else {
                System.out.println("  -> Falha no download. Tentara novamente.");
            }
            return; // Um por ciclo
        }

        System.out.println("[" + agora() + "] Todos os PDFs ja foram processados.");
    }

    // =========================================================================
    // Extrai dados do PDF e atualiza o HTML (uma vez por arquivo)
    // =========================================================================
    private static void processarSeNecessario(String nomeArquivo) {
        if (JA_PROCESSADOS.contains(nomeArquivo.toLowerCase())) return;

        File pdf = new File(PASTA_DOWNLOAD, nomeArquivo);
        if (!pdf.exists()) return;

        System.out.println("  -> Extraindo dados de: " + nomeArquivo);
        Registro reg = extrairDados(pdf);
        REGISTROS.add(reg);
        JA_PROCESSADOS.add(nomeArquivo.toLowerCase());

        System.out.printf("     Nome: %s | Idade: %s | ID Pedido: %s%n",
                reg.nome(), reg.idade(), reg.idPedido());

        gerarHTML(REGISTROS, HTML_SAIDA);
        System.out.println("  -> Relatorio HTML atualizado: " + HTML_SAIDA);
    }

    // =========================================================================
    // PDFBox — Extrai texto e aplica regex para Nome / Idade / ID do Pedido
    // =========================================================================
    private static Registro extrairDados(File pdf) {
        String nome = "-", idade = "-", idPedido = "-";

        try (PDDocument doc = Loader.loadPDF(pdf)) {
            PDFTextStripper stripper = new PDFTextStripper();
            String texto = stripper.getText(doc);

            // Formato: tabela "Campo Valor" sem dois-pontos
            // "Nome Ana Costa"
            nome     = extrair(texto, "(?i)Nome\\s+([A-Za-z\u00C0-\u00FF ]+?)(?=\\s*\\n|\\s*Idade|$)");

            // "Idade 41 anos" ou "Idade 41"
            idade    = extrair(texto, "(?i)Idade\\s+(\\d{1,3})(?:\\s*anos)?");

            // "ID do Pedido PED-2026-5521"
            idPedido = extrair(texto, "(?i)ID do Pedido\\s+([A-Z0-9\\-]+)");

        } catch (Exception e) {
            System.out.println("  [!] Erro ao ler PDF: " + e.getMessage());
        }

        return new Registro(pdf.getName(), nome.strip(), idade.strip(), idPedido.strip());
    }

    private static String extrair(String texto, String padrao) {
        Matcher m = Pattern.compile(padrao).matcher(texto);
        return m.find() ? m.group(1).trim() : "-";
    }

    // =========================================================================
    // Gera / sobrescreve o relatorio HTML
    // =========================================================================
    private static void gerarHTML(List<Registro> registros, String caminho) {

        // ── Linhas da tabela ─────────────────────────────────────────────────
        StringBuilder linhas = new StringBuilder();
        for (int i = 0; i < registros.size(); i++) {
            Registro r      = registros.get(i);
            String   classe = (i % 2 == 0) ? "par" : "impar";
            linhas.append("          <tr class=\"").append(classe).append("\">\n");
            linhas.append("            <td>").append(i + 1).append("</td>\n");
            linhas.append("            <td title=\"").append(esc(r.arquivo())).append("\">")
                    .append(esc(r.arquivo())).append("</td>\n");
            linhas.append("            <td class=\"nome\">").append(esc(r.nome())).append("</td>\n");
            linhas.append("            <td class=\"centro\">").append(esc(r.idade())).append("</td>\n");
            linhas.append("            <td class=\"centro\"><span class=\"badge\">")
                    .append(esc(r.idPedido())).append("</span></td>\n");
            linhas.append("          </tr>\n");
        }

        // ── HTML completo ─────────────────────────────────────────────────────
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html>\n");
        sb.append("<html lang=\"pt-BR\">\n");
        sb.append("<head>\n");
        sb.append("  <meta charset=\"UTF-8\"/>\n");
        sb.append("  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\"/>\n");
        sb.append("  <title>Relatorio de Pedidos</title>\n");
        sb.append("  <style>\n");
        sb.append("    *, *::before, *::after { box-sizing: border-box; margin: 0; padding: 0; }\n");
        sb.append("    body {\n");
        sb.append("      font-family: 'Segoe UI', Arial, sans-serif;\n");
        sb.append("      background: #f0f4f8;\n");
        sb.append("      color: #1a202c;\n");
        sb.append("      min-height: 100vh;\n");
        sb.append("      padding: 2rem 1rem;\n");
        sb.append("    }\n");
        sb.append("    header { text-align: center; margin-bottom: 2rem; }\n");
        sb.append("    header h1 {\n");
        sb.append("      font-size: 2rem; font-weight: 700;\n");
        sb.append("      color: #2b6cb0; letter-spacing: -0.5px;\n");
        sb.append("    }\n");
        sb.append("    header p { margin-top: .4rem; font-size: .9rem; color: #718096; }\n");
        sb.append("    .card {\n");
        sb.append("      max-width: 900px; margin: 0 auto;\n");
        sb.append("      background: #fff; border-radius: 16px;\n");
        sb.append("      box-shadow: 0 4px 24px rgba(0,0,0,.08); overflow: hidden;\n");
        sb.append("    }\n");
        sb.append("    .toolbar {\n");
        sb.append("      display: flex; align-items: center; gap: .75rem;\n");
        sb.append("      padding: 1rem 1.5rem;\n");
        sb.append("      border-bottom: 1px solid #e2e8f0; background: #f7fafc;\n");
        sb.append("    }\n");
        sb.append("    .toolbar input {\n");
        sb.append("      flex: 1; padding: .5rem .85rem;\n");
        sb.append("      border: 1px solid #cbd5e0; border-radius: 8px;\n");
        sb.append("      font-size: .9rem; outline: none; transition: border-color .2s;\n");
        sb.append("    }\n");
        sb.append("    .toolbar input:focus { border-color: #4299e1; }\n");
        sb.append("    .toolbar span { font-size: .85rem; color: #718096; white-space: nowrap; }\n");
        sb.append("    .wrap { overflow-x: auto; }\n");
        sb.append("    table { width: 100%; border-collapse: collapse; font-size: .9rem; }\n");
        sb.append("    thead tr { background: #2b6cb0; color: #fff; }\n");
        sb.append("    thead th {\n");
        sb.append("      padding: .75rem 1rem; text-align: left; font-weight: 600;\n");
        sb.append("      white-space: nowrap; cursor: pointer; user-select: none;\n");
        sb.append("    }\n");
        sb.append("    thead th:hover { background: #2c5282; }\n");
        sb.append("    tbody tr.par   { background: #fff; }\n");
        sb.append("    tbody tr.impar { background: #f7fafc; }\n");
        sb.append("    tbody tr:hover { background: #ebf8ff; transition: background .15s; }\n");
        sb.append("    td {\n");
        sb.append("      padding: .7rem 1rem;\n");
        sb.append("      border-bottom: 1px solid #e2e8f0; vertical-align: middle;\n");
        sb.append("    }\n");
        sb.append("    td.nome   { font-weight: 500; color: #2d3748; }\n");
        sb.append("    td.centro { text-align: center; }\n");
        sb.append("    .badge {\n");
        sb.append("      font-family: 'Courier New', monospace; font-size: .82rem;\n");
        sb.append("      background: #ebf8ff; color: #2b6cb0;\n");
        sb.append("      padding: .2rem .6rem; border-radius: 999px; font-weight: 700;\n");
        sb.append("      display: inline-block;\n");
        sb.append("    }\n");
        sb.append("    .foot {\n");
        sb.append("      padding: .75rem 1.5rem; font-size: .8rem; color: #a0aec0;\n");
        sb.append("      border-top: 1px solid #e2e8f0;\n");
        sb.append("      display: flex; justify-content: space-between;\n");
        sb.append("    }\n");
        sb.append("    .hidden { display: none !important; }\n");
        sb.append("  </style>\n");
        sb.append("</head>\n");
        sb.append("<body>\n");
        sb.append("  <header>\n");
        sb.append("    <h1>&#128203; Relatorio de Pedidos</h1>\n");
        sb.append("    <p>Dados extraidos automaticamente dos PDFs recebidos no WhatsApp</p>\n");
        sb.append("  </header>\n");
        sb.append("  <div class=\"card\">\n");
        sb.append("    <div class=\"toolbar\">\n");
        sb.append("      <input id=\"busca\" type=\"text\"");
        sb.append(" placeholder=\"&#128269;  Buscar por nome, idade ou ID...\" oninput=\"filtrar()\"/>\n");
        sb.append("      <span id=\"contador\">").append(registros.size()).append(" registro(s)</span>\n");
        sb.append("    </div>\n");
        sb.append("    <div class=\"wrap\">\n");
        sb.append("      <table id=\"tabela\">\n");
        sb.append("        <thead>\n");
        sb.append("          <tr>\n");
        sb.append("            <th onclick=\"ordenar(0)\">#</th>\n");
        sb.append("            <th onclick=\"ordenar(1)\">Arquivo PDF</th>\n");
        sb.append("            <th onclick=\"ordenar(2)\">Nome</th>\n");
        sb.append("            <th onclick=\"ordenar(3)\">Idade</th>\n");
        sb.append("            <th onclick=\"ordenar(4)\">ID do Pedido</th>\n");
        sb.append("          </tr>\n");
        sb.append("        </thead>\n");
        sb.append("        <tbody id=\"corpo\">\n");
        sb.append(linhas);
        sb.append("        </tbody>\n");
        sb.append("      </table>\n");
        sb.append("    </div>\n");
        sb.append("    <div class=\"foot\">\n");
        sb.append("      <span>Atualizado em: <strong id=\"ts\"></strong></span>\n");
        sb.append("      <span>WhatsApp PDF Extractor</span>\n");
        sb.append("    </div>\n");
        sb.append("  </div>\n");
        sb.append("  <script>\n");
        sb.append("    document.getElementById('ts').textContent = new Date().toLocaleString('pt-BR');\n");
        sb.append("    function filtrar() {\n");
        sb.append("      const q = document.getElementById('busca').value.toLowerCase();\n");
        sb.append("      const rows = document.querySelectorAll('#corpo tr');\n");
        sb.append("      let vis = 0;\n");
        sb.append("      rows.forEach(tr => {\n");
        sb.append("        const ok = tr.textContent.toLowerCase().includes(q);\n");
        sb.append("        tr.classList.toggle('hidden', !ok);\n");
        sb.append("        if (ok) vis++;\n");
        sb.append("      });\n");
        sb.append("      document.getElementById('contador').textContent = vis + ' registro(s)';\n");
        sb.append("    }\n");
        sb.append("    let dirs = {};\n");
        sb.append("    function ordenar(col) {\n");
        sb.append("      const tbody = document.getElementById('corpo');\n");
        sb.append("      const rows  = Array.from(tbody.rows);\n");
        sb.append("      const asc   = !dirs[col];\n");
        sb.append("      dirs = {}; dirs[col] = asc;\n");
        sb.append("      rows.sort((a, b) => {\n");
        sb.append("        const ta = a.cells[col].textContent.trim().toLowerCase();\n");
        sb.append("        const tb = b.cells[col].textContent.trim().toLowerCase();\n");
        sb.append("        const na = parseFloat(ta), nb = parseFloat(tb);\n");
        sb.append("        if (!isNaN(na) && !isNaN(nb)) return asc ? na - nb : nb - na;\n");
        sb.append("        return asc ? ta.localeCompare(tb,'pt') : tb.localeCompare(ta,'pt');\n");
        sb.append("      });\n");
        sb.append("      rows.forEach(r => tbody.appendChild(r));\n");
        sb.append("    }\n");
        sb.append("  </script>\n");
        sb.append("</body>\n");
        sb.append("</html>\n");

        try (PrintWriter pw = new PrintWriter(new OutputStreamWriter(
                new FileOutputStream(caminho), java.nio.charset.StandardCharsets.UTF_8))) {
            pw.print(sb.toString());
        } catch (Exception e) {
            System.out.println("[!] Erro ao gravar HTML: " + e.getMessage());
        }
    }

    /** Escapa caracteres especiais HTML para evitar XSS nos dados extraidos. */
    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    // =========================================================================
    // WHATSAPP — Download do PDF
    // =========================================================================
    private static boolean baixarPDF(WebDriver driver, Actions actions,
                                     WebElement mensagem, WebElement thumb)
            throws InterruptedException {

        ((JavascriptExecutor) driver).executeScript(
                "arguments[0].scrollIntoView({block: 'center'});", mensagem);
        Thread.sleep(800);
        actions.moveToElement(thumb).click().perform();
        Thread.sleep(2_000);

        int qtdAntes = contarArquivos(PASTA_DOWNLOAD);

        String[] seletores = {
                "//span[text()='Baixar']/ancestor::div[@role='button']",
                "//span[text()='Download']/ancestor::div[@role='button']",
                "//div[@aria-label='Baixar']",
                "//div[@aria-label='Download']",
                "//button[@aria-label='Baixar']",
                "//button[@aria-label='Download']",
                "//div[@data-testid='download']",
                "//a[contains(@href,'.pdf')]"
        };

        boolean clicou = false;
        for (String sel : seletores) {
            try {
                WebElement btn = driver.findElement(By.xpath(sel));
                ((JavascriptExecutor) driver).executeScript("arguments[0].click();", btn);
                clicou = true;
                break;
            } catch (Exception ignored) {}
        }

        if (!clicou) {
            System.out.println("  [!] Botao de download nao encontrado.");
            try { driver.findElement(By.tagName("body"))
                    .sendKeys(org.openqa.selenium.Keys.ESCAPE); }
            catch (Exception ignored) {}
            return false;
        }

        return aguardarDownload(PASTA_DOWNLOAD, qtdAntes);
    }

    // ── Utilitarios ───────────────────────────────────────────────────────────

    private static String agora() {
        return new java.text.SimpleDateFormat("HH:mm:ss").format(new java.util.Date());
    }

    private static boolean jaExiste(String nome, String pasta) {
        File[] arquivos = new File(pasta).listFiles();
        if (arquivos == null) return false;
        return Arrays.stream(arquivos)
                .map(f -> f.getName().toLowerCase())
                .anyMatch(n -> n.equals(nome.toLowerCase()));
    }

    private static int contarArquivos(String pasta) {
        File[] arquivos = new File(pasta).listFiles();
        if (arquivos == null) return 0;
        return (int) Arrays.stream(arquivos)
                .filter(f -> !f.getName().endsWith(".crdownload"))
                .count();
    }

    private static boolean aguardarDownload(String pasta, int qtdAntes)
            throws InterruptedException {

        File dir = new File(pasta);
        for (int i = 0; i < 30; i++) {
            Thread.sleep(1_000);
            if (contarArquivos(pasta) > qtdAntes) {
                File recente = Arrays.stream(Objects.requireNonNull(dir.listFiles()))
                        .filter(f -> !f.getName().endsWith(".crdownload"))
                        .max(Comparator.comparingLong(File::lastModified))
                        .orElse(null);
                if (recente != null) {
                    System.out.println("  -> Salvo: " + recente.getAbsolutePath());
                    return true;
                }
            }
        }
        System.out.println("  [!] Timeout: download nao concluido.");
        return false;
    }
}