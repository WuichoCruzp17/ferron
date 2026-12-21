package ferron.pentaho.output;

import ferron.database.jdbc.AdaptiveStrategy;
import ferron.database.jdbc.KeySql;
import ferron.database.jdbc.KeySql.Operation;

import ferron.database.jdbc.JdbcDialect;
import ferron.database.jdbc.WriteSelection;
import ferron.database.core.WritePlan;
import ferron.database.jdbc.WriteSelection.Mode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CCombo;
import org.eclipse.swt.custom.TableEditor;
import org.eclipse.swt.layout.*;
import org.eclipse.swt.widgets.*;
import org.pentaho.di.core.database.*;
import org.pentaho.di.trans.TransMeta;
import org.pentaho.di.trans.step.*;
import org.pentaho.di.ui.trans.step.BaseStepDialog;

public final class FerronOutputDialog extends BaseStepDialog implements StepDialogInterface {
    private final FerronOutputMeta model;
    private final TransMeta transformation;
    private final String original;
    private String result;
    private CCombo connection;
    private Label connectionStatus;
    private Combo schema, table, mode, operation;
    private Text keys;
    private Combo buffer;
    private Button cacheEnabled, validateCache;
    private Button truncate, binaryCopy, doubleBuffer;
    private Combo adaptiveStrategy;
    private Text name, batch, interval;
    private Table mapping;
    private final List<TableEditor> editors = new ArrayList<>();

    public FerronOutputDialog(Shell parent, Object input, TransMeta trans, String title) {
        super(parent, (BaseStepMeta) input, trans, title);
        model = (FerronOutputMeta) input;
        transformation = trans;
        original = title;
    }

    private void message(String text) {
        MessageBox box = new MessageBox(shell, SWT.OK);
        box.setText("Ferron Database Output");
        box.setMessage(text);
        box.open();
    }

    private Button button(Composite parent, String label, Runnable action) {
        Button b = new Button(parent, SWT.PUSH);
        b.setText(label);
        b.addListener(SWT.Selection, e -> action.run());
        return b;
    }

    private void field(String label, Control control, String value) {
        Label l = new Label(shell, SWT.NONE);
        l.setText(label);
        l.moveAbove(control);
        control.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        if (control instanceof Text) ((Text)control).setText(value == null ? "" : value);
        else ((Combo)control).setText(value == null ? "" : value);
    }

    private void addMapping(String target, String source, String[] names) {
        TableItem item = new TableItem(mapping, SWT.NONE);
        item.setText(0, target);
        CCombo combo = new CCombo(mapping, SWT.BORDER);
        combo.setItems(names);
        combo.setText(source);
        combo.addModifyListener(e -> connectionStatus.setText(""));
        TableEditor editor = new TableEditor(mapping);
        editor.grabHorizontal = true;
        editor.setEditor(combo, item, 1);
        editors.add(editor);
    }

    private String[] inputs() {
        try { return transformation.getPrevStepFields(original).getFieldNames(); }
        catch (Exception e) { return new String[0]; }
    }

    private void validateKeys(Operation op, java.util.List<String> targets) {
        if (op != Operation.INSERT && (truncate.getSelection() || mode.getText().equals("BULK")
                || !interval.getText().trim().isEmpty() || binaryCopy.getSelection() || doubleBuffer.getSelection()))
            throw new IllegalArgumentException("Truncate, BULK and COPY options require INSERT");
        KeySql.validate(op, keys.getText(), targets);
    }

    private void checkMode(java.sql.Connection c, String namespace) throws java.sql.SQLException {
        if (transformation.isUsingUniqueConnections()) {
            connectionStatus.setText("Shared transaction. Check the selected mode in the execution log.");
            return;
        }
        List<WritePlan.Column> columns = new ArrayList<>();
        List<String> targets = new ArrayList<>();
        for (int i = 0; i < editors.size(); i++) {
            if (((CCombo)editors.get(i).getEditor()).getText().isEmpty()) continue;
            String target = mapping.getItem(i).getText(0);
            columns.add(new WritePlan.Column(columns.size(), target));
            targets.add(target);
        }
        if (columns.isEmpty()) {
            connectionStatus.setText("Map at least one field before checking the mode.");
            return;
        }
        String destination = transformation.environmentSubstitute(table.getText());
        int[] types = Destination.types(c, namespace, destination, targets.toArray(new String[0]));
        WritePlan plan = new WritePlan(namespace.isEmpty() ? null : namespace, destination, columns,
                WritePlan.Transaction.WRITER_MANAGED);
        Mode requested = Mode.valueOf(mode.getText());
        try {
            int size = Integer.parseInt(transformation.environmentSubstitute(batch.getText()));
            if (size < 1) throw new NumberFormatException();
            if (interval.getText().trim().isEmpty() && (binaryCopy.getSelection() || doubleBuffer.getSelection())) {
                connectionStatus.setText("Set Stream commit for binary COPY or double buffering.");
                return;
            }
            Operation op = Operation.valueOf(operation.getText());
            if (op != Operation.INSERT) {
                try {
                    java.util.List<String> mappedNames = new java.util.ArrayList<>();
                    for (WritePlan.Column column : columns) mappedNames.add(column.target);
                    validateKeys(op, mappedNames);
                    WriteSelection selected = WriteSelection.keyed(c, plan, types, size, requested, op, keys.getText());
                    connectionStatus.setText(op + " -> " + selected.mode);
                } catch (IllegalArgumentException invalid) { connectionStatus.setText(invalid.getMessage()); }
                return;
            }
            WriteSelection choice = PdiWriteSession.choose(c, plan, types, size, requested,
                    !interval.getText().trim().isEmpty(), truncate.getSelection());
            connectionStatus.setText("Mode preview: " + requested + " -> " + choice.mode + " (" + choice.reason + ")");
        } catch (org.pentaho.di.core.exception.KettleException failure) {
            connectionStatus.setText(failure.getMessage().trim());
        } catch (NumberFormatException invalid) {
            connectionStatus.setText("Enter a positive batch size.");
        }
    }

    private void inspect(String mode) {
        connectionStatus.setText("");
        DatabaseMeta meta = transformation.findDatabase(connection.getText());
        if (meta == null) { message("Select a connection."); return; }
        Database db = new Database(transformation, (DatabaseMeta)meta.clone());
        db.shareVariablesWith(transformation);
        try {
            db.connect();
            java.sql.Connection c = db.getConnection();
            String namespace = transformation.environmentSubstitute(schema.getText());
            if (mode.equals("test")) {
                connectionStatus.setText("Connection successful.");
            } else if (mode.equals("mode")) {
                checkMode(c, namespace);
            } else if (mode.equals("fields")) {
                Set<String> fields = Destination.columns(c, namespace,
                        transformation.environmentSubstitute(table.getText())).keySet();
                String[] names = inputs();
                if (names.length == 0) { message("Connect an input step with fields first."); return; }
                for (TableEditor editor : editors) {
                    editor.getEditor().dispose();
                    editor.dispose();
                }
                editors.clear();
                mapping.removeAll();
                for (String target : fields) {
                    String match = "";
                    for (String n : names) if (n.equalsIgnoreCase(target)) { match = n; break; }
                    addMapping(target, match, names);
                }
            } else {
                boolean schemas = mode.equals("schemas");
                Combo box = schemas ? schema : table;
                String previous = box.getText();
                String[] choices;
                if (schemas) {
                    JdbcDialect.Namespace kind = JdbcDialect.detect(c.getMetaData()).namespace;
                    if (kind == JdbcDialect.Namespace.NONE) {
                        message("This driver uses unqualified tables. Leave Schema / catalog blank.");
                        return;
                    }
                    choices = kind == JdbcDialect.Namespace.CATALOG ? db.getCatalogs() : db.getSchemas();
                } else {
                    choices = Destination.tables(c, namespace).toArray(new String[0]);
                }
                box.setItems(choices == null ? new String[0] : choices);
                box.setText(previous);
                box.setListVisible(true);
            }
        } catch (Exception e) {
            message("Check connection, schema or catalog, table name, driver and read permissions.");
        } finally {
            db.disconnect();
        }
    }

    private TableMetadataCache capture(DatabaseMeta meta, List<String> src, List<String> dst) {
        if (!cacheEnabled.getSelection()) return TableMetadataCache.OFF;
        Database db = new Database(transformation, (DatabaseMeta)meta.clone());
        db.shareVariablesWith(transformation);
        try {
            org.pentaho.di.core.row.RowMetaInterface input = transformation.getPrevStepFields(original);
            org.pentaho.di.core.row.ValueMetaInterface[] fields =
                    new org.pentaho.di.core.row.ValueMetaInterface[src.size()];
            for (int i = 0; i < fields.length; i++) {
                int index = input.indexOfValue(src.get(i));
                if (index < 0) throw new IllegalArgumentException();
                fields[i] = input.getValueMeta(index);
            }
            db.connect();
            TableMetadataCache.Lookup lookup = new TableMetadataCache.Lookup(
                    transformation.environmentSubstitute(meta.getName()),
                    transformation.environmentSubstitute(schema.getText()),
                    transformation.environmentSubstitute(table.getText()),
                    src.toArray(new String[0]), dst.toArray(new String[0]), fields);
            return lookup.capture(db.getConnection(), validateCache.getSelection());
        } catch (Exception failure) {
            message("Cannot cache metadata. Check mappings and SELECT access or disable Cache table metadata.");
            return null;
        } finally { db.disconnect(); }
    }

    private void save(boolean refreshOnly) {
        DatabaseMeta db = transformation.findDatabase(connection.getText());
        if (db == null || name.getText().trim().isEmpty() || table.getText().trim().isEmpty()) {
            message("Step name, connection and table are required."); return;
        }
        try {
            if (Integer.parseInt(transformation.environmentSubstitute(batch.getText())) <= 0)
                throw new NumberFormatException();
        } catch (NumberFormatException e) { message("Enter a positive batch size."); return; }
        List<String> src = new ArrayList<>(), dst = new ArrayList<>();
        Set<String> available = new HashSet<>(java.util.Arrays.asList(inputs()));
        for (int i = 0; i < editors.size(); i++) {
            String value = ((CCombo)editors.get(i).getEditor()).getText();
            if (value.isEmpty()) continue;
            if (!available.isEmpty() && !available.contains(value)) {
                message("Unknown input field " + value); return;
            }
            src.add(value);
            dst.add(mapping.getItem(i).getText(0));
        }
        if (src.isEmpty()) { message("Map at least one field."); return; }
        String period = interval.getText().trim();
        if (!period.isEmpty()) {
            if (!mode.getText().equals("BULK") && !mode.getText().equals("AUTO")) {
                message("Clear stream commit for JDBC or BATCH."); return;
            }
            try {
                if (Integer.parseInt(transformation.environmentSubstitute(period)) < 0)
                    throw new NumberFormatException();
            } catch (NumberFormatException e) { message("Use 0, a positive row count or blank."); return; }
        }
        if (period.isEmpty() && (binaryCopy.getSelection() || doubleBuffer.getSelection())) {
            message("Set Stream commit (rows) for binary COPY or double buffering."); return;
        }
        Operation op = Operation.valueOf(operation.getText());
        try {
            validateKeys(op, dst);
        } catch (IllegalArgumentException invalid) { message(invalid.getMessage()); return; }
        TableMetadataCache snapshot = capture(db, src, dst);
        if (snapshot == null) return;
        if (refreshOnly) {
            connectionStatus.setText(snapshot.reusable()
                    ? "Checked " + dst.size() + " columns. OK refreshes and saves the metadata."
                    : "Driver identity unavailable. Execution will query the table.");
            return;
        }
        model.cache = snapshot;
        model.operation = op;
        model.keys = keys.getText().trim();
        model.setTruncateTable(truncate.getSelection());
        model.binaryCopy = binaryCopy.getSelection();
        model.adaptiveStrategy = AdaptiveStrategy.valueOf(adaptiveStrategy.getText());
        model.doubleBuffer = doubleBuffer.getSelection();
        model.bufferKiB = Integer.parseInt(buffer.getText());
        model.commitRows = period;
        model.mode = Mode.valueOf(mode.getText());
        model.setDatabaseMeta(db);
        model.setSchemaName(schema.getText());
        model.setTableName(table.getText());
        model.setCommitSize(batch.getText());
        model.setSpecifyFields(true);
        model.setFieldStream(src.toArray(new String[0]));
        model.setFieldDatabase(dst.toArray(new String[0]));
        model.setChanged();
        result = name.getText().trim();
        shell.dispose();
    }

    @Override public String open() {
        shell = new Shell(getParent(), SWT.DIALOG_TRIM | SWT.RESIZE | SWT.APPLICATION_MODAL);
        shell.setText("Ferron Database Output");
        shell.setLayout(new GridLayout(3, false));
        field("Step name", name = new Text(shell, SWT.BORDER), original);
        new Label(shell, SWT.NONE);
        Composite line = new Composite(shell, SWT.NONE);
        line.setLayout(new FormLayout());
        line.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        connection = addConnectionLine(line, null, 22, 5);
        if (model.getDatabaseMeta() != null) connection.setText(model.getDatabaseMeta().getName());
        else if (transformation.nrDatabases() == 1 && connection.getItemCount() == 1)
            connection.select(0);
        button(shell, "Test", () -> inspect("test"));
        connectionStatus = new Label(shell, SWT.NONE);
        connectionStatus.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
        connection.addModifyListener(e -> connectionStatus.setText(""));
        for (Control child : connection.getParent().getChildren()) {
            if (child instanceof Button)
                child.addListener(SWT.Selection, e -> connectionStatus.setText(""));
        }
        field("Schema / catalog", schema = new Combo(shell, SWT.DROP_DOWN), model.getSchemaName());
        button(shell, "Browse", () -> inspect("schemas"));
        field("Table", table = new Combo(shell, SWT.DROP_DOWN), model.getTableName());
        button(shell, "Tables", () -> inspect("tables"));
        operation = new Combo(shell, SWT.READ_ONLY);
        for (Operation op : Operation.values()) operation.add(op.name());
        field("Operation", operation, model.operation.name());
        new Label(shell, SWT.NONE);
        field("Key columns", keys = new Text(shell, SWT.BORDER), model.keys);
        keys.setToolTipText("Mapped database names separated by commas. DELETE uses only these columns.");
        new Label(shell, SWT.NONE);
        mode = new Combo(shell, SWT.READ_ONLY);
        for (Mode value : Mode.values()) mode.add(value.name());
        field("Write mode", mode, model.mode.name());
        button(shell, "Check mode", () -> inspect("mode"))
                .setToolTipText("Preview strategy for mapped columns. Does not write rows or test COPY encoding.");
        field("Batch size", batch = new Text(shell, SWT.BORDER), model.getCommitSize());
        button(shell, "Get fields", () -> inspect("fields"));
        adaptiveStrategy = new Combo(shell, SWT.READ_ONLY);
        for (AdaptiveStrategy strategy : AdaptiveStrategy.values()) adaptiveStrategy.add(strategy.name());
        field("Adaptive JDBC batches", adaptiveStrategy, model.adaptiveStrategy.name());
        adaptiveStrategy.setToolTipText("BATCH only. OFF keeps fixed sends. MEMORY monitors JVM heap. "
                + "LATENCY monitors executeBatch time. BALANCED uses both. Commit size stays fixed.");
        new Label(shell, SWT.NONE);
        Runnable updateAdaptive = () -> adaptiveStrategy.setEnabled(
                mode.getText().equals("BATCH") || mode.getText().equals("AUTO"));
        mode.addListener(SWT.Modify, e -> updateAdaptive.run());
        updateAdaptive.run();
        field("Stream commit (rows)", interval = new Text(shell, SWT.BORDER), model.commitRows);
        interval.setToolTipText("Dedicated BULK only. Blank = per batch. 0 = commit at end.");
        new Label(shell, SWT.NONE);
        buffer = new Combo(shell, SWT.READ_ONLY);
        buffer.setItems(new String[]{"256", "512", "1024", "2048", "4096"});
        field("Stream buffer (KiB)", buffer, Integer.toString(model.bufferKiB));
        buffer.setToolTipText("Applies only to streaming COPY with Stream commit set.");
        new Label(shell, SWT.NONE);
        binaryCopy = new Button(shell, SWT.CHECK);
        binaryCopy.setText("Binary COPY");
        binaryCopy.setSelection(model.binaryCopy);
        binaryCopy.setToolTipText("PostgreSQL streaming only. Text, integers, date and boolean.");
        doubleBuffer = new Button(shell, SWT.CHECK);
        doubleBuffer.setText("Double buffer");
        doubleBuffer.setSelection(model.doubleBuffer);
        doubleBuffer.setToolTipText("Overlap encoding and ordered delivery. Uses two stream buffers.");
        new Label(shell, SWT.NONE);
        truncate = new Button(shell, SWT.CHECK);
        truncate.setText("Truncate table");
        truncate.setSelection(model.truncateTable());
        for (Control control : new Control[]{schema, table, mode, batch, interval, operation, keys})
            control.addListener(SWT.Modify, e -> connectionStatus.setText(""));
        for (Button option : new Button[]{truncate, binaryCopy, doubleBuffer})
            option.addListener(SWT.Selection, e -> connectionStatus.setText(""));
        Label warning = new Label(shell, SWT.WRAP);
        warning.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));
        warning.setText("Removes all existing rows before the first write on every run. Some databases commit immediately.");
        cacheEnabled = new Button(shell, SWT.CHECK);
        cacheEnabled.setText("Cache table metadata");
        cacheEnabled.setSelection(model.cache.enabled);
        validateCache = new Button(shell, SWT.CHECK);
        validateCache.setText("Validate on execution");
        validateCache.setSelection(model.cache.validate);
        validateCache.setToolTipText("Compare mapped columns before writing. Always checked for truncate.");
        Button refresh = button(shell, "Refresh metadata", () -> save(true));
        Runnable updateCache = () -> {
            validateCache.setEnabled(cacheEnabled.getSelection());
            refresh.setEnabled(cacheEnabled.getSelection());
        };
        cacheEnabled.addListener(SWT.Selection, e -> updateCache.run());
        updateCache.run();
        Label hint = new Label(shell, SWT.NONE);
        hint.setText("Get fields resets mappings. Leave input blank to omit a column.");
        hint.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
        mapping = new Table(shell, SWT.BORDER | SWT.FULL_SELECTION | SWT.V_SCROLL);
        mapping.setHeaderVisible(true);
        mapping.setLinesVisible(true);
        mapping.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true, 3, 1));
        for (String label : new String[]{"Database column", "Input field"}) {
            TableColumn col = new TableColumn(mapping, SWT.NONE);
            col.setText(label);
            col.setWidth(285);
        }
        String[] names = inputs();
        if (model.getFieldDatabase() != null)
            for (int i = 0; i < model.getFieldDatabase().length; i++)
                addMapping(model.getFieldDatabase()[i], model.getFieldStream()[i], names);
        Composite actions = new Composite(shell, SWT.NONE);
        actions.setLayoutData(new GridData(SWT.CENTER, SWT.CENTER, true, false, 3, 1));
        actions.setLayout(new RowLayout());
        button(actions, "OK", () -> save(false));
        button(actions, "Cancel", shell::dispose);
        shell.addListener(SWT.Dispose, e -> editors.forEach(TableEditor::dispose));
        shell.setSize(820, 735);
        shell.setMinimumSize(550, 410);
        Display display = shell.getDisplay();
        shell.open();
        while (!shell.isDisposed()) if (!display.readAndDispatch()) display.sleep();
        return result;
    }
}
