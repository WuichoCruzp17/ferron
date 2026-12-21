package ferron;

import java.nio.file.Files;
import java.nio.file.Paths;
import static java.nio.charset.StandardCharsets.UTF_8;
import com.google.gson.*;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.*;
import org.eclipse.swt.widgets.*;
import org.pentaho.di.trans.TransMeta;
import org.pentaho.di.trans.step.StepDialogInterface;
import org.pentaho.di.ui.trans.step.BaseStepDialog;

public class FerronInputDialog extends BaseStepDialog implements StepDialogInterface {
    private final FerronInputMeta meta;
    private final TransMeta transformation;
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    private static String batchSize(JsonObject options) {
        return options.has("chunkSize") ? options.get("chunkSize").toString() : Integer.toString(FerronInputMeta.DEFAULT_CHUNK_SIZE);
    }

    // The JSON remains the only persisted source of the batch size.
    private static void applyBatchSize(Text config, Text size) {
        String text = size.getText().trim();
        if (!text.matches("[1-9][0-9]*"))
            throw new IllegalArgumentException("El tamaño del lote debe ser un entero positivo.");
        JsonObject options = JsonParser.parseString(config.getText()).getAsJsonObject();
        if (text.equals(batchSize(options))) return;
        long count = Long.parseLong(text);
        options.addProperty("chunkSize", count);
        JsonObject csv = options.has("csvOptions") ? options.getAsJsonObject("csvOptions") : new JsonObject();
        long limit = csv.has("chunkSize") ? csv.get("chunkSize").getAsLong() : 1000;
        if (count > limit) {
            csv.addProperty("chunkSize", count);
            options.add("csvOptions", csv);
        }
        config.setText(PRETTY.toJson(options));
    }

    public FerronInputDialog(Shell parent, Object input, TransMeta trans, String name) {
        super(parent, (org.pentaho.di.trans.step.BaseStepMeta) input, trans, name);
        meta = (FerronInputMeta) input;
        transformation = trans;
    }

    private void label(String text) {
        Label label = new Label(shell, SWT.NONE);
        label.setText(text);
    }

    private Button button(String text, int style) {
        Button button = new Button(shell, style);
        button.setText(text);
        return button;
    }

    private void error(Exception e) {
        MessageBox box = new MessageBox(shell, SWT.ICON_ERROR | SWT.OK);
        box.setText("Ferron CSV Input");
        box.setMessage(e.getMessage() == null ? e.toString() : e.getMessage());
        box.open();
    }

    @Override public String open() {
        shell = new Shell(getParent(), SWT.DIALOG_TRIM | SWT.RESIZE | SWT.APPLICATION_MODAL);
        shell.setText("Ferron CSV Input");
        shell.setLayout(new GridLayout(3, false));
        label("Nombre del paso");
        Text name = new Text(shell, SWT.BORDER);
        name.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        name.setText(stepname);
        label("Archivo CSV");
        Text csv = new Text(shell, SWT.BORDER);
        csv.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        csv.setData("id", "csv");
        csv.setText(meta.csv == null ? "" : meta.csv);
        Button browse = button("Examinar…", SWT.PUSH);
        browse.addListener(SWT.Selection, event -> {
            FileDialog dialog = new FileDialog(shell, SWT.OPEN);
            dialog.setFilterExtensions(new String[]{"*.csv", "*.*"});
            String file = dialog.open();
            if (file != null) csv.setText(file);
        });
        Button discover = button("Cargar columnas", SWT.PUSH);
        discover.setData("id", "discover");
        discover.setToolTipText("Leer hasta 200 registros del CSV sin ejecutar la transformación.");
        Composite csvSettings = new Composite(shell, SWT.NONE);
        csvSettings.setLayout(new GridLayout(3, false));
        Button load = button("Importar JSON…", SWT.PUSH);
        ColumnEditor editor = new ColumnEditor(shell, csv, transformation, PRETTY, csvSettings, meta.csv == null || meta.csv.isEmpty());
        Text config = editor.config;
        Group performance = new Group(shell, SWT.NONE);
        performance.setText("Rendimiento");
        performance.setLayout(new GridLayout(2, false));
        performance.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
        new Label(performance, SWT.NONE).setText("Tamaño del lote (filas)");
        Text size = new Text(performance, SWT.BORDER);
        size.setData("id", "size");
        size.setLayoutData(new GridData(110, SWT.DEFAULT));
        size.setToolTipText("Actualiza chunkSize en el JSON y eleva el límite de lectura si es necesario.");
        new Label(performance, SWT.NONE).setText("Modo de transferencia");
        Combo mode = new Combo(performance, SWT.READ_ONLY);
        mode.setData("id", "transport");
        mode.setItems(new String[]{"Compatible (JSON)", "Alto rendimiento (FTB1)"});
        mode.select(meta.binary ? 1 : 0);
        mode.setToolTipText("FTB1 requiere el ejecutable de esta versión y admite hasta 64 MiB por mensaje.");
        Button prefetch = new Button(performance, SWT.CHECK);
        prefetch.setData("id", "prefetch");
        prefetch.setText("Activar lectura anticipada (Prefetch)");
        prefetch.setSelection(meta.prefetchEnabled());
        Button profile = new Button(performance, SWT.CHECK);
        profile.setData("id", "profile");
        profile.setText("Activar estadísticas de rendimiento");
        profile.setSelection(meta.profileEnabled(transformation));
        profile.setToolTipText("Muestra tiempos de lectura, conversión y entrega en el registro básico.");
        config.addModifyListener(event -> {
            try {
                size.setEnabled(true);
                size.setText(batchSize(JsonParser.parseString(config.getText()).getAsJsonObject()));
            } catch (RuntimeException incomplete) {
                size.setEnabled(false);
                size.setText("");
            }
        });
        size.addListener(SWT.FocusOut, event -> {
            try { applyBatchSize(config, size); }
            catch (RuntimeException invalid) { /* Aceptar reports errors. Cancel must remain available. */ }
        });
        config.setText(meta.config == null ? "" : meta.config);
        load.addListener(SWT.Selection, event -> {
            FileDialog dialog = new FileDialog(shell, SWT.OPEN);
            dialog.setFilterExtensions(new String[]{"*.json", "*.*"});
            String file = dialog.open();
            if (file == null) return;
            try {
                String text = new String(Files.readAllBytes(Paths.get(file)), UTF_8);
                config.setText(PRETTY.toJson(JsonParser.parseString(text).getAsJsonObject()));
            } catch (Exception e) { error(e); }
        });
        Button strict = button("Marcar la transformación como fallida si se rechazan filas", SWT.CHECK);
        strict.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 3, 1));
        strict.setSelection(meta.strict);
        Label hint = new Label(shell, SWT.WRAP);
        hint.setText("El tipo date sin formato entrega texto. Revisa los tipos sugeridos antes de aceptar.");
        hint.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
        label("");
        Button ok = button("Aceptar", SWT.PUSH);
        ok.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, true, false));
        Button cancel = button("Cancelar", SWT.PUSH);
        cancel.setData("id", "cancel");
        String dateHint = hint.getText();
        Runnable validateSize = () -> {
            String value = size.getText().trim();
            boolean valid = value.matches("[1-9][0-9]*");
            if (valid) {
                try { Long.parseLong(value); }
                catch (NumberFormatException overflow) { valid = false; }
            }
            ok.setEnabled(valid && discover.getEnabled());
            hint.setText(valid ? dateHint : (size.isEnabled()
                    ? "El tamaño del lote debe ser un entero positivo."
                    : "Revisa la sintaxis del JSON para editar el tamaño del lote."));
        };
        discover.addListener(SWT.Selection, e -> {
            editor.load(discover, this::error, validateSize);
            validateSize.run();
        });
        size.addModifyListener(e -> validateSize.run());
        validateSize.run();
        stepname = null;
        cancel.addListener(SWT.Selection, e -> shell.close());
        ok.addListener(SWT.Selection, event -> {
            try {
                if (csv.getText().trim().isEmpty() || name.getText().trim().isEmpty())
                    throw new IllegalArgumentException("Indica un nombre y un archivo CSV.");
                FerronInputMeta edited = new FerronInputMeta();
                if (size.isEnabled()) applyBatchSize(config, size);
                edited.config = config.getText();
                JsonObject options = edited.options();
                if (options.getAsJsonObject("schema").getAsJsonArray("primaryKeys").size() == 0)
                    throw new IllegalArgumentException("Marca al menos una clave primaria en Columnas.");
                JsonObject checked = options.deepCopy();
                ColumnSample.syncKeys(checked);
                if (!checked.get("schema").equals(options.get("schema")))
                    throw new IllegalArgumentException("Revisa primaryKeys e isPrimaryKey en el JSON.");
                FerronInputMeta.layout(options, name.getText());
                stepname = name.getText().trim();
                meta.csv = csv.getText().trim();
                meta.config = edited.config;
                meta.strict = strict.getSelection();
                meta.binary = mode.getSelectionIndex() == 1;
                meta.prefetch = prefetch.getSelection();
                meta.profile = profile.getSelection();
                meta.setChanged();
                shell.close();
            } catch (Exception e) { error(e); }
        });
        shell.setDefaultButton(ok);
        org.eclipse.swt.graphics.Rectangle area = shell.getMonitor().getClientArea();
        shell.setSize(Math.min(940, area.width), Math.min(740, area.height));
        shell.open();
        Display display = shell.getDisplay();
        while (!shell.isDisposed()) {
            if (!display.readAndDispatch()) display.sleep();
        }
        return stepname;
    }
}
