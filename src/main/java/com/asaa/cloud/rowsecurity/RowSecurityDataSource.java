package com.asaa.cloud.rowsecurity;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

import javax.sql.DataSource;

import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Makes "no organization" the default of every connection, whoever asks for one. Before the first statement of a
 * transaction, and again after the scope changed, it switches to the restricted role and sets the scope, for that
 * transaction only ({@code set_config(..., true)} is SET LOCAL): PostgreSQL itself forgets both at commit or rollback,
 * so nothing is left on a pooled connection, also behind a transaction-level pooler. A statement outside a transaction
 * could not be restricted that way, so it is refused instead of running with the owner's rights.
 *
 * <p>Passes everything through until {@link #enforce} is called, so migrations and Hibernate's schema check run as the
 * owner, and stays that way when the restricted role is not available.
 */
class RowSecurityDataSource extends DelegatingDataSource {

    @Configuration(proxyBeanMethods = false)
    static class Wrapping {
        @Bean
        static BeanPostProcessor rowSecurityDataSourceWrapper() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof DataSource ds && !(bean instanceof RowSecurityDataSource) ? new RowSecurityDataSource(ds) : bean;
                }
            };
        }
    }

    /** What the rest of a transaction may see. {@code owner} is for {@link PlatformPath} only. */
    record Scope(boolean owner, UUID organizationId, UUID personId) {
        static final Scope NOTHING = new Scope(false, null, null);
        static final Scope PLATFORM = new Scope(true, null, null);

        static Scope organization(UUID id) {
            return new Scope(false, id, null);
        }

        static Scope person(UUID id) {
            return new Scope(false, null, id);
        }
    }

    interface ScopedConnection extends Connection {
        Scope scope();

        /** Takes effect with the next statement. */
        void scope(Scope scope);
    }

    private volatile String role;

    RowSecurityDataSource(DataSource target) {
        super(target);
    }

    /** From now on, every connection handed out is bound to this role. */
    void enforce(String restrictedRole) {
        role = restrictedRole;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return scoped(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return scoped(super.getConnection(username, password));
    }

    private Connection scoped(Connection connection) {
        return role != null ? (Connection) Proxy.newProxyInstance(ScopedConnection.class.getClassLoader(),
            new Class<?>[] {ScopedConnection.class}, new Handler(connection, role)) : connection;
    }

    private static final class Handler implements InvocationHandler {

        private final Connection connection;
        private final String role;
        private Scope wanted = Scope.NOTHING;
        private Scope applied; // null: nothing set in this transaction yet

        Handler(Connection connection, String role) {
            this.connection = connection;
            this.role = role;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            switch (method.getName()) {
                case "scope" -> {
                    if (args == null) {
                        return wanted;
                    }
                    wanted = (Scope) args[0];
                    return null;
                }
                case "equals" -> {
                    return proxy == args[0];
                }
                case "hashCode" -> {
                    return System.identityHashCode(proxy);
                }
                case "createStatement", "prepareStatement", "prepareCall" -> apply();
                default -> {
                }
            }
            try {
                return method.invoke(connection, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            } finally {
                switch (method.getName()) {
                    case "commit", "setAutoCommit" -> reset();
                    case "rollback" -> {
                        if (args == null) {
                            reset();
                        } else {
                            applied = null; // rolling back to a savepoint also undoes what was set after it
                        }
                    }
                    default -> {
                    }
                }
            }
        }

        private void reset() {
            wanted = Scope.NOTHING;
            applied = null;
        }

        private void apply() throws SQLException {
            if (wanted.equals(applied)) {
                return;
            }
            if (connection.getAutoCommit()) {
                throw new SQLException("Row-level security: this statement is outside a transaction, so no organization can "
                    + "be set for it. Run it in a transaction");
            }
            try (PreparedStatement set = connection.prepareStatement("SELECT set_config('role', ?, true), "
                    + "set_config('asaa.organization_id', ?, true), set_config('asaa.person_id', ?, true)")) {
                set.setString(1, wanted.owner() ? "none" : role);
                set.setString(2, text(wanted.organizationId()));
                set.setString(3, text(wanted.personId()));
                set.execute();
            }
            applied = wanted;
        }

        private static String text(UUID id) {
            return id == null ? "" : id.toString();
        }
    }
}
