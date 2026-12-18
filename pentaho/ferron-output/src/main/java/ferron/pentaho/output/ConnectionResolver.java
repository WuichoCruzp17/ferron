package ferron.pentaho.output;

import org.pentaho.di.core.database.DatabaseMeta;
import org.pentaho.di.core.exception.KettleException;
import org.pentaho.di.core.variables.VariableSpace;
import org.pentaho.di.repository.ObjectId;
import org.pentaho.di.repository.Repository;
import org.pentaho.di.trans.Trans;

/** Resolve a PDI connection reference without copying credentials into the step. */
final class ConnectionResolver {
    private ConnectionResolver() {}

    static DatabaseMeta resolve(Trans trans, VariableSpace variables, String reference)
            throws KettleException {
        String name = reference == null ? null : variables.environmentSubstitute(reference);
        if (name == null || name.trim().isEmpty() || name.contains("${"))
            throw new KettleException("Missing or unresolved database connection name");
        DatabaseMeta found = trans.getTransMeta().findDatabase(name);
        Repository repository = trans.getRepository();
        if (repository == null) repository = trans.getTransMeta().getRepository();
        if (found == null && repository != null) {
            // File repositories interpret names as .kdb files. Accept names only.
            if (name.contains("/") || name.contains("\\") || name.contains(":")
                    || name.equals(".") || name.equals(".."))
                throw new KettleException("Expected a repository connection name");
            try {
                ObjectId id = repository.getDatabaseID(name);
                if (id != null) found = repository.loadDatabaseMeta(id, null);
            } catch (KettleException failure) {
                throw new KettleException("Cannot read the database connection from the PDI repository");
            }
        }
        if (found == null) throw new KettleException("Database connection not found in PDI");
        DatabaseMeta local = (DatabaseMeta) found.clone();
        local.shareVariablesWith(variables);
        return local;
    }
}
