/*
 * Copyright (c) 2011-2014 The original author or authors
 * ------------------------------------------------------
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * and Apache License v2.0 which accompanies this distribution.
 *
 *     The Eclipse Public License is available at
 *     http://www.eclipse.org/legal/epl-v10.html
 *
 *     The Apache License v2.0 is available at
 *     http://www.opensource.org/licenses/apache2.0.php
 *
 * You may elect to redistribute this code under either of these licenses.
 */

package io.vertx.jdbcclient;

import io.vertx.core.Vertx;
import io.vertx.ext.unit.TestContext;
import io.vertx.ext.unit.junit.VertxUnitRunner;
import io.vertx.sqlclient.Pool;
import io.vertx.sqlclient.PoolOptions;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * A transaction must leave the connection in autocommit mode when it ends. On a pooled connection
 * the recycled connection is reused by later leases: if COMMIT/ROLLBACK leaves autocommit off,
 * every subsequent bare statement on that connection runs in a silent implicit transaction — its
 * acknowledged writes are not durable and a later lease's rollback can erase them.
 */
@RunWith(VertxUnitRunner.class)
public class TransactionAutoCommitRestoreTest {

  private static final String JDBC_URL = "jdbc:hsqldb:mem:" + TransactionAutoCommitRestoreTest.class.getSimpleName();

  private Vertx vertx;
  private Pool client;

  @Before
  public void setUp() throws SQLException {
    vertx = Vertx.vertx();
    try (Connection conn = DriverManager.getConnection(JDBC_URL); Statement st = conn.createStatement()) {
      st.execute("CREATE TABLE IF NOT EXISTS autocommit_restore_test (id INT)");
      st.execute("DELETE FROM autocommit_restore_test");
    }
    // a single connection so the statement after the transaction reuses the recycled connection
    client = JDBCPool.pool(
      vertx,
      new JDBCConnectOptions().setJdbcUrl(JDBC_URL),
      new PoolOptions().setMaxSize(1));
  }

  @After
  public void after(TestContext ctx) {
    client.close().onComplete(ctx.asyncAssertSuccess(v -> {
      vertx.close().onComplete(ctx.asyncAssertSuccess());
    }));
  }

  @Test
  public void testBareStatementAfterTransactionIsCommitted(TestContext should) {
    client
      .withTransaction(conn -> conn.query("INSERT INTO autocommit_restore_test VALUES (1)").execute())
      // bare statement on the recycled connection: must run in autocommit mode
      .compose(v -> client.query("INSERT INTO autocommit_restore_test VALUES (2)").execute())
      .onComplete(should.asyncAssertSuccess(v -> {
        // an independent connection only sees the second row if it was actually committed
        try (Connection conn = DriverManager.getConnection(JDBC_URL); Statement st = conn.createStatement()) {
          ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM autocommit_restore_test WHERE id = 2");
          rs.next();
          should.assertEquals(1, rs.getInt(1));
        } catch (SQLException e) {
          should.fail(e);
        }
      }));
  }
}
