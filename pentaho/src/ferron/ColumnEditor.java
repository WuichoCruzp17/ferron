package ferron;

import com.google.gson.*;
import java.util.*;
import java.nio.file.Path;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.TableEditor;
import org.eclipse.swt.layout.*;
import org.eclipse.swt.widgets.*;
import org.pentaho.di.trans.TransMeta;

final class ColumnEditor {
    private static final String[] TYPES = {"string", "integer", "float", "Number", "BigNumber", "boolean", "date", "json", "vector"};
    private final TabFolder tabs;
    private final Table grid, preview;
    private final Combo type, format;
    private final TableEditor typeCell, formatCell;
    private final Button nullable, primary;
    private final Label status;
    final Text config;
    private final Gson pretty;
    private final Text csv;
    private final TransMeta trans;
    private JsonObject options;
    private JsonElement csvSettingsSnapshot;
    private Map<String, Integer> lengths = Collections.emptyMap();
    private volatile Process process;
    private volatile boolean closed;
    private boolean writing, fresh;
    private final Combo delimiter;
    private final Button headers;
    private static final String[] DELIMITERS = {",", ";", "\t", "|"};

    ColumnEditor(Shell shell, Text csv, TransMeta trans, Gson pretty, Composite csvSettings, boolean fresh) {
        this.fresh = fresh;
        this.csv = csv;
        this.trans = trans;
        this.pretty = pretty;
        tabs = new TabFolder(shell, SWT.NONE);
        tabs.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1));
        Composite page = new Composite(tabs, SWT.NONE);
        page.setLayout(new GridLayout(6, false));
        tab("Columnas", page);
        grid = table(page, "columns");
        grid.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 6, 1));
        String[] labels = {"#", "Nombre", "Tipo", "Formato", "Long. máx.", "Nulos", "Clave"};
        int[] widths = {44, 195, 95, 240, 98, 68, 68};
        for (int i = 0; i < labels.length; i++) column(grid, labels[i], widths[i]);
        type = new Combo(grid, SWT.READ_ONLY);
        typeCell = cell();
        type.setData("id", "fieldType");
        type.setItems(TYPES);
        format = new Combo(grid, SWT.READ_ONLY);
        formatCell = cell();
        format.setData("id", "fieldFormat");
        nullable = check(page, "Admite nulos", "nullable");
        primary = check(page, "Clave primaria", "primary");
        status = new Label(page, SWT.WRAP);
        status.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 6, 1));
        preview = table(tabs, "preview");
        tab("Vista previa", preview);
        config = new Text(tabs, SWT.MULTI | SWT.BORDER | SWT.H_SCROLL | SWT.V_SCROLL);
        config.setData("id", "config");
        tab("JSON avanzado", config);
        grid.addListener(SWT.Selection, e -> select());
        grid.addListener(SWT.MouseDown, e -> {
            if (e.button != 1) return;
            org.eclipse.swt.graphics.Point point = new org.eclipse.swt.graphics.Point(e.x, e.y);
            TableItem row = grid.getItem(point);
            if (row == null) return;
            Combo target = row.getBounds(2).contains(point) ? type :
                    row.getBounds(3).contains(point) ? format : null;
            if (target == null) return;
            grid.setSelection(row);
            select();
            grid.getDisplay().asyncExec(() -> {
                if (!row.isDisposed() && grid.getSelectionIndex() == grid.indexOf(row)
                        && target.isVisible() && target.isEnabled()) {
                    target.setFocus();
                    target.setListVisible(true);
                }
            });
        });
        for (Control field : new Control[]{type, format, nullable, primary})
            field.addListener(SWT.Selection, e -> change((Control)e.widget));
        new Label(csvSettings, SWT.NONE).setText("Separador");
        delimiter = new Combo(csvSettings, SWT.READ_ONLY);
        delimiter.setData("id", "delimiter");
        delimiter.setItems(new String[]{"Coma", "Punto y coma", "Tabulador", "Barra vertical", "Otro (JSON)"});
        headers = check(csvSettings, "Con encabezados", "headers");
        delimiter.addListener(SWT.Selection, e -> updateCsv(true));
        headers.addListener(SWT.Selection, e -> updateCsv(false));
        config.addModifyListener(e -> { if (!writing) refresh(); });
        csv.addModifyListener(e -> clearSample());
        shell.addDisposeListener(e -> {
            closed = true;
            Process running = process;
            if (running != null) running.destroyForcibly();
        });
    }

    private TableEditor cell() {
        TableEditor editor = new TableEditor(grid);
        editor.grabHorizontal = true;
        editor.minimumHeight = grid.getItemHeight();
        grid.addDisposeListener(e -> editor.dispose());
        return editor;
    }

    private void tab(String title, Control content) {
        TabItem item = new TabItem(tabs, SWT.NONE);
        item.setText(title);
        item.setControl(content);
    }

    private static Button check(Composite page, String text, String id) {
        Button button = new Button(page, SWT.CHECK);
        button.setText(text);
        button.setData("id", id);
        return button;
    }

    private static Table table(Composite page, String id) {
        Table table = new Table(page, SWT.BORDER | SWT.SINGLE | SWT.FULL_SELECTION | SWT.V_SCROLL | SWT.H_SCROLL);
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        table.setData("id", id);
        return table;
    }

    private static void column(Table table, String title, int width) {
        TableColumn c = new TableColumn(table, SWT.LEFT);
        c.setText(title.replace("&", "&&"));
        c.setWidth(width);
    }

    private void clearSample() {
        lengths = Collections.emptyMap();
        csvSettingsSnapshot = null;
        preview.removeAll();
        for (TableColumn column : preview.getColumns()) column.dispose();
        if (options != null) {
            for (TableItem item : grid.getItems()) item.setText(4, "");
            message();
        }
    }

    private void updateCsv(boolean separator) {
        if (options == null) return;
        int index = delimiter.getSelectionIndex();
        if (separator && index == DELIMITERS.length) {
            tabs.setSelection(2);
            refresh();
            return;
        }
        JsonObject csvOptions = options.has("csvOptions") ? options.getAsJsonObject("csvOptions") : new JsonObject();
        if (separator) csvOptions.addProperty("delimiter", DELIMITERS[index]);
        else csvOptions.addProperty("hasHeaders", headers.getSelection());
        options.add("csvOptions", csvOptions);
        clearSample();
        config.setText(pretty.toJson(options));
    }

    private void refresh() {
        int selected = grid.getSelectionIndex();
        grid.removeAll();
        try {
            options = JsonParser.parseString(config.getText()).getAsJsonObject();
            JsonObject settings = options.has("csvOptions") ? options.getAsJsonObject("csvOptions") : new JsonObject();
            String separator = settings.has("delimiter") ? settings.get("delimiter").getAsString() : ",";
            int index = Arrays.asList(DELIMITERS).indexOf(separator);
            delimiter.select(index < 0 ? DELIMITERS.length : index);
            headers.setSelection(!settings.has("hasHeaders") || settings.get("hasHeaders").getAsBoolean());
            JsonArray columns = ColumnSample.columns(options);
            if (!columnsNamesMatch(columns) || !Objects.equals(csvSettingsSnapshot, options.get("csvOptions")))
                clearSample();
            for (int i = 0; i < columns.size(); i++) {
                new TableItem(grid, SWT.NONE);
                paint(i);
            }
            grid.setSelection(selected >= 0 && selected < grid.getItemCount() ? selected : 0);
            message();
        } catch (RuntimeException incomplete) {
            options = null;
            grid.removeAll();
            status.setText("Revisa el esquema en JSON avanzado.");
        }
        delimiter.setEnabled(options != null);
        headers.setEnabled(options != null);
        select();
    }

    private boolean columnsNamesMatch(JsonArray columns) {
        if (columns.size() != lengths.size()) return false;
        int i = 0;
        for (String name : lengths.keySet())
            if (!name.equals(columns.get(i++).getAsJsonObject().get("propertyName").getAsString())) return false;
        return true;
    }

    private JsonObject at(int i) { return ColumnSample.columns(options).get(i).getAsJsonObject(); }

    private void paint(int i) {
        JsonObject field = at(i);
        String name = field.get("propertyName").getAsString();
        Integer max = lengths.get(name);
        grid.getItem(i).setText(new String[]{Integer.toString(i + 1), name, field.get("dataType").getAsString(),
                field.has("format") ? field.get("format").getAsString() : "", max == null ? "" : max.toString(),
                field.get("nullable").getAsBoolean() ? "Sí" : "No", field.get("isPrimaryKey").getAsBoolean() ? "Sí" : ""});
    }

    private void select() {
        int i = grid.getSelectionIndex();
        boolean enabled = i >= 0 && options != null;
        type.setVisible(enabled);
        format.setVisible(false);
        type.setEnabled(enabled);
        primary.setEnabled(enabled);
        format.setEnabled(false);
        nullable.setEnabled(false);
        if (!enabled) return;
        JsonObject field = at(i);
        typeCell.setEditor(type, grid.getItem(i), 2);
        type.setText(field.get("dataType").getAsString());
        boolean date = "date".equals(type.getText());
        java.util.List<String> masks;
        switch (type.getText()) {
            case "integer": masks = NumberColumn.INTEGERS; break;
            case "string": masks = StringColumn.FORMATS; break;
            case "date": masks = DateColumn.FORMATS; break;
            default: masks = NumberColumn.supports(type.getText()) ? NumberColumn.FORMATS : Collections.emptyList();
        }
        format.setEnabled(!masks.isEmpty());
        format.removeAll();
        format.add(date ? "Sin formato (texto)" : "Sin formato");
        for (String value : masks) format.add(value);
        if (format.isEnabled()) {
            formatCell.setEditor(format, grid.getItem(i), 3);
            format.setVisible(true);
        }
        format.select(0);
        if (field.has("format")) format.setText(field.get("format").getAsString());
        nullable.setSelection(field.get("nullable").getAsBoolean());
        primary.setSelection(field.get("isPrimaryKey").getAsBoolean());
        nullable.setEnabled(!primary.getSelection());
    }

    private void change(Control control) {
        int i = grid.getSelectionIndex();
        if (options == null || i < 0) return;
        JsonObject field = at(i);
        if (control == type) {
            String old = field.get("dataType").getAsString();
            if (!old.equals(type.getText()) && !(NumberColumn.supports(old) && NumberColumn.supports(type.getText())))
                field.remove("format");
            field.addProperty("dataType", type.getText());
        } else if (control == format) {
            if (format.getSelectionIndex() == 0) field.remove("format");
            else field.addProperty("format", format.getText());
        } else if (control == nullable) {
            field.addProperty("nullable", nullable.getSelection());
        } else {
            field.addProperty("isPrimaryKey", primary.getSelection());
            if (primary.getSelection()) field.addProperty("nullable", false);
            ColumnSample.syncKeys(options);
        }
        writing = true;
        try { config.setText(pretty.toJson(options)); }
        finally { writing = false; }
        paint(i);
        select();
        message();
    }

    private void message() {
        String sample = lengths.isEmpty() ? "Pulsa Cargar columnas para leer el CSV." :
                "Vista previa: " + preview.getItemCount() + " filas. Longitud máxima observada en la muestra.";
        status.setText(options.getAsJsonObject("schema").getAsJsonArray("primaryKeys").size() == 0
                ? "Selecciona una columna y marca Clave primaria antes de aceptar." : sample);
    }

    private void apply(ColumnSample sample) {
        if (!sample.removed.isEmpty()) {
            MessageBox box = new MessageBox(tabs.getShell(), SWT.ICON_QUESTION | SWT.YES | SWT.NO);
            box.setMessage("El CSV no incluye estas columnas. ¿Quitarlas del esquema?\n" + String.join(", ", sample.removed));
            if (box.open() != SWT.YES) return;
        }
        clearSample();
        lengths = sample.lengths;
        csvSettingsSnapshot = sample.options.get("csvOptions");
        for (String name : lengths.keySet()) column(preview, name, 145);
        for (int i = 0; i < Math.min(sample.rows.size(), 20); i++) {
            JsonArray row = sample.rows.get(i).getAsJsonArray();
            TableItem item = new TableItem(preview, SWT.NONE);
            for (int j = 0; j < row.size(); j++) {
                String value = row.get(j).getAsString();
                item.setText(j, value.length() <= 200 ? value : value.substring(0, 200) + "…");
            }
        }
        fresh = false;
        config.setText(pretty.toJson(sample.options));
        tabs.setSelection(0);
        grid.setFocus();
    }

    void load(Button button, java.util.function.Consumer<Exception> error, Runnable validateSize) {
        try {
            String source = csv.getText().trim();
            if (source.isEmpty()) throw new IllegalArgumentException("Selecciona un archivo CSV.");
            Path path = FerronInput.csvPath(trans.environmentSubstitute(source));
            String original = config.getText();
            JsonObject request = JsonParser.parseString(original).getAsJsonObject();
            Display display = tabs.getDisplay();
            button.setEnabled(false);
            button.setText("Leyendo…");
            Thread task = new Thread(() -> {
                try {
                    ColumnSample sample = ColumnSample.read(FerronInput.executable(), path, request, fresh, p -> {
                        process = p;
                        if (closed) p.destroyForcibly();
                    });
                    if (!closed) display.asyncExec(() -> {
                        if (closed) return;
                        if (original.equals(config.getText()) && source.equals(csv.getText().trim())) apply(sample);
                        else error.accept(new IllegalStateException("Cambió el CSV o el esquema. Vuelve a cargar las columnas."));
                    });
                } catch (Exception failure) {
                    if (!closed) display.asyncExec(() -> { if (!closed) error.accept(failure); });
                } finally {
                    process = null;
                    if (!closed) display.asyncExec(() -> {
                        if (!closed) {
                            button.setText("Cargar columnas");
                            button.setEnabled(true);
                            validateSize.run();
                        }
                    });
                }
            }, "ferron-csv-sample");
            task.setDaemon(true);
            task.start();
        } catch (Exception failure) { error.accept(failure); }
    }
}