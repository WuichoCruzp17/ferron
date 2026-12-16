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

    public FerronInputDialog(Shell parent, Object input, TransMeta trans, String name) {
        super(parent, (org.pentaho.di.trans.step.BaseStepMeta) input, trans, name);
        meta = (FerronInputMeta) input;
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
        csv.setText(meta.csv == null ? "" : meta.csv);
        Button browse = button("Examinar…", SWT.PUSH);
        browse.addListener(SWT.Selection, event -> {
            FileDialog dialog = new FileDialog(shell, SWT.OPEN);
            dialog.setFilterExtensions(new String[]{"*.csv", "*.*"});
            String file = dialog.open();
            if (file != null) csv.setText(file);
        });
        label("Configuración de Ferron (JSON)");
        label("");
        Button load = button("Importar JSON…", SWT.PUSH);
        Text config = new Text(shell, SWT.MULTI | SWT.BORDER | SWT.H_SCROLL | SWT.V_SCROLL);
        config.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1));
        config.setText(meta.config == null ? "" : meta.config);
        load.addListener(SWT.Selection, event -> {
            FileDialog dialog = new FileDialog(shell, SWT.OPEN);
            dialog.setFilterExtensions(new String[]{"*.json", "*.*"});
            String file = dialog.open();
            if (file == null) return;
            try {
                String text = new String(Files.readAllBytes(Paths.get(file)), UTF_8);
                config.setText(new GsonBuilder().setPrettyPrinting().create()
                        .toJson(JsonParser.parseString(text).getAsJsonObject()));
            } catch (Exception e) { error(e); }
        });
        Button strict = button("Marcar la transformación como fallida si se rechazan filas", SWT.CHECK);
        strict.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 3, 1));
        strict.setSelection(meta.strict);
        Label hint = new Label(shell, SWT.WRAP);
        hint.setText("Para entregar fechas Date, añade \"format\": \"yyyy-MM-dd\" a una columna date. "
                + "Sin format se entrega texto. Las filas ya entregadas no se revierten.");
        hint.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
        label("");
        Button ok = button("Aceptar", SWT.PUSH);
        ok.setLayoutData(new GridData(SWT.RIGHT, SWT.CENTER, true, false));
        Button cancel = button("Cancelar", SWT.PUSH);
        stepname = null;
        cancel.addListener(SWT.Selection, e -> shell.close());
        ok.addListener(SWT.Selection, event -> {
            try {
                if (csv.getText().trim().isEmpty() || name.getText().trim().isEmpty())
                    throw new IllegalArgumentException("Indica un nombre y un archivo CSV.");
                FerronInputMeta edited = new FerronInputMeta();
                edited.config = config.getText();
                FerronInputMeta.layout(edited.options(), name.getText());
                stepname = name.getText().trim();
                meta.csv = csv.getText().trim();
                meta.config = edited.config;
                meta.strict = strict.getSelection();
                meta.setChanged();
                shell.close();
            } catch (Exception e) { error(e); }
        });
        shell.setDefaultButton(ok);
        shell.setSize(780, 560);
        shell.open();
        Display display = shell.getDisplay();
        while (!shell.isDisposed()) {
            if (!display.readAndDispatch()) display.sleep();
        }
        return stepname;
    }
}
