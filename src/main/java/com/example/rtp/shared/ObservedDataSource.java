package com.example.rtp.shared;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.function.UnaryOperator;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Wraps the pool so every statement is timed into {@link QueryStats} and can be rewritten for the database in use
 * ({@link SqlDialect}). A {@link DelegatingDataSource}, so Spring Boot still finds the Hikari pool behind it for
 * its metrics.
 */
public class ObservedDataSource extends DelegatingDataSource {

    private static final Set<String> EXECUTE = Set.of("execute", "executeQuery", "executeUpdate", "executeLargeUpdate",
            "executeBatch", "executeLargeBatch");

    private final UnaryOperator<String> rewrite;

    public ObservedDataSource(DataSource target, UnaryOperator<String> rewrite) {
        super(target);
        this.rewrite = rewrite;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return connection(obtainTargetDataSource().getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return connection(obtainTargetDataSource().getConnection(username, password));
    }

    private Connection connection(Connection target) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                (InvocationHandler) (proxy, method, args) -> {
                    String name = method.getName();
                    if ((name.equals("prepareStatement") || name.equals("prepareCall")) && args != null && args[0] instanceof String sql) {
                        String actual = rewrite.apply(sql);
                        args[0] = actual;
                        Object st = invoke(target, method, args);
                        return statement((Statement) st, actual, method.getReturnType());
                    }
                    if (name.equals("createStatement")) {
                        return statement((Statement) invoke(target, method, args), null, Statement.class);
                    }
                    if (name.equals("unwrap") && args != null && ((Class<?>) args[0]).isInstance(target)) {
                        return target;
                    }
                    return invoke(target, method, args);
                });
    }

    private Object statement(Statement target, String preparedSql, Class<?> type) {
        Class<?> iface = type.isInterface() ? type : PreparedStatement.class;
        return Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[] {iface}, (proxy, method, args) -> {
            if (!EXECUTE.contains(method.getName())) {
                return invoke(target, method, args);
            }
            String sql = preparedSql;
            if (args != null && args.length > 0 && args[0] instanceof String s) {
                sql = rewrite.apply(s);
                args[0] = sql;
            }
            long start = System.nanoTime();
            try {
                Object result = invoke(target, method, args);
                QueryStats.INSTANCE.record(sql, System.nanoTime() - start, rows(result), null);
                return result;
            } catch (SQLException e) {
                QueryStats.INSTANCE.record(sql, System.nanoTime() - start, 0, e);
                throw e;
            }
        });
    }

    private static long rows(Object result) {
        if (result instanceof Integer i) {
            return i;
        }
        if (result instanceof Long l) {
            return l;
        }
        if (result instanceof int[] a) {
            long n = 0;
            for (int x : a) {
                n += Math.max(x, 0);
            }
            return n;
        }
        return 0;
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
