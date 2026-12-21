package ferron.pentaho.output;

import java.util.OptionalInt;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CCombo;
import org.eclipse.swt.custom.TableEditor;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableItem;

final class MappingRow {
    final String target;
    private final TableItem item;
    private final CCombo source;
    private final Button validate;
    private final TableEditor inputEditor, checkEditor;
    private boolean eligible;

    MappingRow(Table table, String target, String value, String[] names, Button master, Runnable modified) {
        this.target = target;
        item = new TableItem(table, SWT.NONE);
        item.setText(0, target);
        source = new CCombo(table, SWT.BORDER);
        source.setItems(names);
        source.setText(value);
        inputEditor = new TableEditor(table);
        inputEditor.grabHorizontal = true;
        inputEditor.setEditor(source, item, 1);
        validate = new Button(table, SWT.CHECK);
        validate.setToolTipText("Select length validation for " + target);
        checkEditor = new TableEditor(table);
        checkEditor.horizontalAlignment = SWT.CENTER;
        checkEditor.minimumWidth = validate.computeSize(SWT.DEFAULT, SWT.DEFAULT).x;
        checkEditor.setEditor(validate, item, 4);
        source.addModifyListener(e -> {
            updateEnabled(master.getSelection());
            modified.run();
        });
        item.addListener(SWT.Dispose, e -> {
            inputEditor.dispose();
            checkEditor.dispose();
            source.dispose();
            validate.dispose();
        });
    }

    String input() { return source.getText(); }
    boolean selected() { return validate.getSelection(); }

    void metadata(DestinationColumn column, boolean selected, boolean enabled) {
        OptionalInt length = column == null ? OptionalInt.empty() : column.textLength();
        eligible = length.isPresent();
        item.setText(2, column == null ? "" : column.typeName);
        item.setText(3, eligible ? Integer.toString(length.getAsInt()) : "");
        // An uncached mapping can be reopened offline without losing a saved choice.
        validate.setSelection(selected && (column == null || eligible));
        updateEnabled(enabled);
    }

    void updateEnabled(boolean enabled) {
        validate.setEnabled(enabled && eligible && !input().isEmpty());
    }
}
