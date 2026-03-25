package com.evalart.automation.pages;

import com.evalart.automation.core.BasePage;
import org.openqa.selenium.*;
import org.openqa.selenium.support.ui.Select;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class FormPage extends BasePage {

    private final By formContainer = By.cssSelector("form");
    private final By submitBtn = By.xpath(".//button[normalize-space()='Enviar' or @type='submit'] | .//input[@type='submit']");
    private final By cycleText = By.xpath("//*[contains(.,'Se encuentra en el ciclo') and contains(.,'de 10')]");

    public FormPage(WebDriver driver) {
        super(driver);
    }

    public boolean isLoaded() {
        try {
            waitVisible(formContainer);
            return true;
        } catch (TimeoutException e) {
            return false;
        }
    }

    /** Resuelve las 4 consignas del ciclo y envía el formulario (por tarjeta/bloque). */
    public void solveAndSubmit() {
        WebElement form = waitVisible(formContainer);

        // Las preguntas vienen en "cards" tipo bg-white
        List<WebElement> cards = form.findElements(By.cssSelector("div.bg-white"));
        if (cards.isEmpty()) cards = form.findElements(By.xpath(".//div[contains(@class,'bg-white')]"));

        for (WebElement card : cards) {
            if (!isInteractable(card)) continue;

            boolean hasControl = !card.findElements(By.cssSelector("input, select, textarea")).isEmpty();
            if (!hasControl) continue;

            solveCard(card);
        }

        // Enviar
        WebElement btn = firstVisible(form, submitBtn);
        if (btn != null) clickOrJs(btn);
        else click(submitBtn);
    }

    /** Espera cambio de ciclo o salida del form (éxito). Si no avanza, lanza TimeoutException. */
    public void waitNextCycleOrSuccess(int expectedCycle) {
        long end = System.currentTimeMillis() + 20000;
        while (System.currentTimeMillis() < end) {
            if (driver.findElements(formContainer).isEmpty()) return;

            try {
                WebElement el = driver.findElement(cycleText);
                Matcher m = Pattern.compile("Se encuentra en el ciclo\\s+(\\d+)\\s+de\\s+(\\d+)").matcher(el.getText());
                if (m.find() && Integer.parseInt(m.group(1)) == expectedCycle) return;
            } catch (Exception ignore) {}

            try { Thread.sleep(250); } catch (InterruptedException ignored) {}
        }
        throw new TimeoutException("No avanzó al ciclo " + expectedCycle + ". Respuesta incorrecta o campo requerido sin completar.");
    }

    // ================== Resolver una tarjeta ==================

    private void solveCard(WebElement card) {
        String text = safeText(card);
        String lowerText = lower(text);

        // 1) CHECKBOX simple o múltiples
        List<WebElement> cbs = card.findElements(By.cssSelector("input[type='checkbox']"));
        if (!cbs.isEmpty()) {
            // Caso especial: "Selecciona todos los múltiplos de N"
            Integer divisor = parseMultiplesDivisor(text);
            if (divisor != null) {
                solveMultiplesCheckboxes(card, divisor);
                return;
            }

            // Checkbox simple
            WebElement cb = firstVisible(card, By.cssSelector("input[type='checkbox']"));
            if (cb != null) {
                boolean shouldCheck = shouldCheckCheckbox(text);
                if (cb.isSelected() != shouldCheck) clickOrJs(cb);
            }
            return;
        }

        // 2) DATE SELECTOR
        WebElement date = firstVisible(card, By.cssSelector("input[type='date']"));
        if (date != null) {
            LocalDate d = parseRelativeDateSmart(text);
            if (d != null) setDateInput(date, d);
            return;
        }

        // 3) REPETIR LETRA (textarea o input text)
        if (lowerText.contains("escriba")) {
            String repeated = parseRepeatChars(text);
            if (repeated != null) {
                WebElement ta = firstVisible(card, By.cssSelector("textarea"));
                if (ta != null) { clearAndType(ta, repeated); return; }

                WebElement tx = firstVisible(card, By.cssSelector("input[type='text']"));
                if (tx != null) { clearAndType(tx, repeated); return; }
            }
        }

        // 4) CONTEO DE EMOJIS (input number)
        WebElement number = firstVisible(card, By.cssSelector("input[type='number']"));
        if (number != null && lowerText.contains("indique cuantos")) {
            Integer count = parseEmojiCountFromCard(card);
            if (count != null) clearAndType(number, String.valueOf(count));
            return;
        }

        // 5) OPERACIÓN MATEMÁTICA (select / radio / input)
        if (isMathCard(lowerText)) {
            String exprRaw = extractExpressionFromCard(card);
            String expr = sanitizeExpression(exprRaw); // quita "=?" y basura
            if (expr != null) {
                long value = evalSimpleLong(expr);

                // select
                WebElement sel = firstVisible(card, By.cssSelector("select"));
                if (sel != null) {
                    selectOptionByNumber(sel, value);
                    return;
                }

                // radio por value (más robusto)
                WebElement radio = firstVisible(card, By.cssSelector("input[type='radio'][value='" + value + "']"));
                if (radio != null) { clickOrJs(radio); return; }

                // fallback label exacto
                List<WebElement> labels = card.findElements(By.xpath(".//label[normalize-space()='" + value + "']"));
                if (!labels.isEmpty()) { clickOrJs(labels.get(0)); return; }

                // input text/number dentro de la tarjeta
                WebElement in = firstVisible(card, By.cssSelector("input[type='text'], input[type='number']"));
                if (in != null) { clearAndType(in, String.valueOf(value)); return; }
            }
            return;
        }

        // 6) SELECT genérico (si aparece algún caso no matemático)
        WebElement sel = firstVisible(card, By.cssSelector("select"));
        if (sel != null) {
            String chosen = pickOptionMentionedInText(sel, text);
            if (chosen != null) {
                try { new Select(sel).selectByVisibleText(chosen); } catch (Exception ignore) {}
            }
            return;
        }

        // 7) RADIO genérico (si aparece algún caso no matemático)
        List<WebElement> radios = card.findElements(By.cssSelector("input[type='radio']"));
        if (!radios.isEmpty()) {
            WebElement chosen = pickRadioMentionedInText(card, text);
            if (chosen != null) clickOrJs(chosen);
        }
    }

    private boolean isMathCard(String lowerText) {
        return lowerText.contains("operación matemática") || lowerText.contains("operacion matematica");
    }

    /** Elimina "=?" y cualquier cosa no válida de la expresión */
    private String sanitizeExpression(String raw) {
        if (raw == null) return null;
        String expr = raw.trim();

        // corta todo desde '=' (incluye casos "=?" o "= ?")
        int eq = expr.indexOf('=');
        if (eq >= 0) expr = expr.substring(0, eq);

        // deja solo dígitos y operadores
        expr = expr.replaceAll("\\s+", "");
        expr = expr.replaceAll("[^0-9+\\-*/]", "");

        return expr.isEmpty() ? null : expr;
    }

    // ================== Múltiplos de N (checkboxes) ==================

    private Integer parseMultiplesDivisor(String text) {
        Matcher m = Pattern.compile("mult[ií]plos\\s+de\\s+(\\d+)",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(text);
        if (m.find()) return Integer.parseInt(m.group(1));
        return null;
    }

    private void solveMultiplesCheckboxes(WebElement card, int divisor) {
        List<WebElement> labels = card.findElements(By.tagName("label"));

        for (WebElement label : labels) {
            WebElement cb;
            try {
                cb = label.findElement(By.cssSelector("input[type='checkbox']"));
            } catch (NoSuchElementException e) {
                continue;
            }

            String labelText = safeText(label).replaceAll("\\s+", " ").trim();
            Matcher nm = Pattern.compile("(-?\\d+)").matcher(labelText);
            if (!nm.find()) continue;

            int n = Integer.parseInt(nm.group(1));
            boolean shouldBeChecked = (n % divisor == 0);

            try {
                if (cb.isSelected() != shouldBeChecked) clickOrJs(cb);
            } catch (StaleElementReferenceException ignored) {
                // si re-renderiza, reintenta una vez
                try {
                    WebElement cb2 = label.findElement(By.cssSelector("input[type='checkbox']"));
                    if (cb2.isSelected() != shouldBeChecked) clickOrJs(cb2);
                } catch (Exception ignore2) {}
            }
        }
    }

    // ================== Checkbox simple ==================

    private boolean shouldCheckCheckbox(String text) {
        String t = lower(text);
        if (t.contains("desmarque") || t.contains("no marque") || t.contains("no marcar") || t.contains("no seleccione")) return false;
        if (t.contains("marque") || t.contains("seleccione")) return true;
        return true;
    }

    // ================== Emoji count (elige el <p> con MÁS ocurrencias del emoji objetivo) ==================

    private Integer parseEmojiCountFromCard(WebElement card) {
        String t = safeText(card);

        Matcher m = Pattern.compile("Indique\\s+cu[aá]ntos\\s+(\\S+)\\s+hay",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(t);
        if (!m.find()) return null;
        String target = m.group(1).trim();

        List<WebElement> ps = card.findElements(By.cssSelector("p.text-center.text-xl"));
        if (ps.isEmpty()) ps = card.findElements(By.tagName("p"));

        int bestCount = -1;
        for (WebElement p : ps) {
            String compact = safeText(p).replaceAll("\\s+", "");
            if (compact.isEmpty()) continue;

            int c = countOccurrences(compact, target);
            if (c > bestCount) bestCount = c;
        }

        if (bestCount < 0) return null;
        return bestCount;
    }

    private int countOccurrences(String text, String token) {
        if (token == null || token.isEmpty()) return 0;
        return text.split(Pattern.quote(token), -1).length - 1;
    }

    // ================== Matemática por DOM ==================

    private String extractExpressionFromCard(WebElement card) {
        List<WebElement> bold = card.findElements(By.cssSelector("p.font-bold"));
        if (!bold.isEmpty()) {
            String expr = safeText(bold.get(0)).trim();
            if (!expr.isEmpty()) return expr;
        }

        Matcher m = Pattern.compile("operaci[oó]n\\s+matem[aá]tica\\s*:?\\s*([\\d\\s+\\-*/=?]+)",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(safeText(card));
        if (m.find()) return m.group(1);
        return null;
    }

    // ================== Select helpers ==================

    private void selectOptionByNumber(WebElement selectEl, long value) {
        String v = String.valueOf(value);
        Select s = new Select(selectEl);

        try { s.selectByValue(v); return; } catch (Exception ignore) {}
        try { s.selectByVisibleText(v); return; } catch (Exception ignore) {}

        for (WebElement opt : s.getOptions()) {
            String txt = opt.getText() == null ? "" : opt.getText().trim();
            String val = opt.getAttribute("value") == null ? "" : opt.getAttribute("value").trim();
            if (v.equals(txt) || v.equals(val)) {
                try { s.selectByVisibleText(opt.getText()); }
                catch (Exception e) { s.selectByValue(opt.getAttribute("value")); }
                return;
            }
        }
        throw new NoSuchElementException("No se encontró la opción '" + v + "' en el select.");
    }

    private String pickOptionMentionedInText(WebElement selectEl, String cardText) {
        Select s = new Select(selectEl);
        for (WebElement opt : s.getOptions()) {
            String txt = opt.getText() == null ? "" : opt.getText().trim();
            if (txt.isEmpty()) continue;
            if (lower(cardText).contains(lower(txt))) return txt;
        }
        return null;
    }

    private WebElement pickRadioMentionedInText(WebElement card, String cardText) {
        List<WebElement> labels = card.findElements(By.tagName("label"));
        for (WebElement l : labels) {
            String txt = l.getText() == null ? "" : l.getText().trim();
            if (txt.isEmpty()) continue;
            if (lower(cardText).contains(lower(txt))) return l;
        }
        return firstVisible(card, By.cssSelector("input[type='radio']"));
    }

    // ================== Fecha robusta ==================

    private void setDateInput(WebElement dateEl, LocalDate date) {
        JavascriptExecutor js = (JavascriptExecutor) driver;
        String iso = date.format(DateTimeFormatter.ISO_LOCAL_DATE);
        String mmddyyyy = date.format(DateTimeFormatter.ofPattern("MM/dd/yyyy"));
        String digits = date.format(DateTimeFormatter.ofPattern("MMddyyyy"));

        try { js.executeScript("arguments[0].scrollIntoView({block:'center'});", dateEl); } catch (Exception ignore) {}
        try { dateEl.click(); } catch (Exception ignore) {}

        try {
            js.executeScript(
                    "arguments[0].value = arguments[1];" +
                            "arguments[0].dispatchEvent(new Event('input',{bubbles:true}));" +
                            "arguments[0].dispatchEvent(new Event('change',{bubbles:true}));",
                    dateEl, iso
            );
        } catch (Exception ignore) {}
        if (isValidDateInput(dateEl)) return;

        try { clearWithKeys(dateEl); dateEl.sendKeys(iso); dateEl.sendKeys(Keys.TAB); } catch (Exception ignore) {}
        if (isValidDateInput(dateEl)) return;

        try { clearWithKeys(dateEl); dateEl.sendKeys(mmddyyyy); dateEl.sendKeys(Keys.TAB); } catch (Exception ignore) {}
        if (isValidDateInput(dateEl)) return;

        try { clearWithKeys(dateEl); dateEl.sendKeys(digits); dateEl.sendKeys(Keys.TAB); } catch (Exception ignore) {}
        if (isValidDateInput(dateEl)) return;

        try {
            js.executeScript(
                    "arguments[0].valueAsDate = new Date(Date.UTC(arguments[1], arguments[2]-1, arguments[3]));" +
                            "arguments[0].dispatchEvent(new Event('input',{bubbles:true}));" +
                            "arguments[0].dispatchEvent(new Event('change',{bubbles:true}));",
                    dateEl, date.getYear(), date.getMonthValue(), date.getDayOfMonth()
            );
        } catch (Exception ignore) {}
        if (isValidDateInput(dateEl)) return;

        String current = "";
        try { current = (String) js.executeScript("return arguments[0].value;", dateEl); } catch (Exception ignore) {}
        throw new RuntimeException("No pude completar la fecha. Valor actual del input='" + current + "'");
    }

    private boolean isValidDateInput(WebElement el) {
        try {
            Object ok = ((JavascriptExecutor) driver)
                    .executeScript("return !!arguments[0].value && (!arguments[0].checkValidity || arguments[0].checkValidity());", el);
            return ok instanceof Boolean && (Boolean) ok;
        } catch (Exception e) {
            String v = el.getAttribute("value");
            return v != null && !v.isBlank();
        }
    }

    private void clearWithKeys(WebElement el) {
        try {
            el.click();
            el.sendKeys(Keys.chord(Keys.CONTROL, "a"));
            el.sendKeys(Keys.DELETE);
        } catch (Exception ignore) {
            ((JavascriptExecutor) driver).executeScript("arguments[0].value='';", el);
        }
    }

    // ================== Helpers comunes ==================

    private void clearAndType(WebElement el, String value) {
        try {
            el.click();
            el.sendKeys(Keys.chord(Keys.CONTROL, "a"));
            el.sendKeys(Keys.DELETE);
            el.sendKeys(value);
        } catch (Exception ex) {
            ((JavascriptExecutor) driver).executeScript(
                    "arguments[0].value = arguments[1];" +
                            "arguments[0].dispatchEvent(new Event('input',{bubbles:true}));" +
                            "arguments[0].dispatchEvent(new Event('change',{bubbles:true}));",
                    el, value
            );
        }
    }

    private void clickOrJs(WebElement el) {
        try { el.click(); }
        catch (Exception e) { jsClick(el); }
    }

    private WebElement firstVisible(WebElement scope, By locator) {
        List<WebElement> els = scope.findElements(locator);
        for (WebElement el : els) if (isInteractable(el)) return el;
        return null;
    }

    private boolean isInteractable(WebElement el) {
        try { return el != null && el.isDisplayed() && el.isEnabled(); }
        catch (StaleElementReferenceException e) { return false; }
    }

    private String safeText(WebElement el) {
        try { return el.getText() == null ? "" : el.getText(); }
        catch (Exception e) { return ""; }
    }

    private String lower(String s) {
        return s == null ? "" : s.toLowerCase();
    }

    // ================== Parsers ==================

    private LocalDate parseRelativeDateSmart(String txt) {
        Pattern p = Pattern.compile(
                "(\\d{1,3})\\s*d[ií]as.*?(antes de|desde el)\\s*:?\\s*(\\d{2}/\\d{2}/\\d{4})",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL
        );
        Matcher m = p.matcher(txt);
        if (m.find()) {
            int days = Integer.parseInt(m.group(1));
            String op = lower(m.group(2));
            LocalDate base = LocalDate.parse(m.group(3), DateTimeFormatter.ofPattern("dd/MM/yyyy"));
            return op.contains("antes") ? base.minusDays(days) : base.plusDays(days);
        }
        return null;
    }

    private String parseRepeatChars(String txt) {
        Pattern p = Pattern.compile(
                "Escriba\\s+(\\d{1,4})\\s+veces\\s+la\\s+letra\\s+[\"“”']?([^\"“”'\\s])[\"“”']?",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
        );
        Matcher m = p.matcher(txt);
        if (m.find()) {
            int times = Integer.parseInt(m.group(1));
            String ch = m.group(2);
            return ch.repeat(times);
        }
        return null;
    }

    /** Evaluador simple con prioridad * y /, luego + y - (sin paréntesis). */
    private long evalSimpleLong(String expr) {
        List<String> tokens = new ArrayList<>();
        StringBuilder num = new StringBuilder();

        for (int i = 0; i < expr.length(); i++) {
            char c = expr.charAt(i);
            if (c == '+' || c == '-' || c == '*' || c == '/') {
                if (num.length() == 0 && (c == '+' || c == '-')) {
                    num.append(c);
                } else {
                    tokens.add(num.toString());
                    num.setLength(0);
                    tokens.add(String.valueOf(c));
                }
            } else {
                num.append(c);
            }
        }
        if (num.length() > 0) tokens.add(num.toString());

        // * y /
        List<String> pass1 = new ArrayList<>();
        for (int i = 0; i < tokens.size();) {
            if (i + 1 < tokens.size() && (tokens.get(i + 1).equals("*") || tokens.get(i + 1).equals("/"))) {
                long a = Long.parseLong(tokens.get(i));
                String op = tokens.get(i + 1);
                long b = Long.parseLong(tokens.get(i + 2));
                long r = op.equals("*") ? a * b : a / b;
                tokens.set(i + 2, String.valueOf(r));
                i += 2;
            } else {
                pass1.add(tokens.get(i));
                i++;
            }
        }

        // + y -
        long result = Long.parseLong(pass1.get(0));
        for (int j = 1; j < pass1.size(); j += 2) {
            String op = pass1.get(j);
            long b = Long.parseLong(pass1.get(j + 1));
            if (op.equals("+")) result += b;
            else result -= b;
        }
        return result;
    }
}