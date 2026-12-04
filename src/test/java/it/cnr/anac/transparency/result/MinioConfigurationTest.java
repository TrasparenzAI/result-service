/*
 * Copyright (C) 2026 Consiglio Nazionale delle Ricerche
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU Affero General Public License as
 *     published by the Free Software Foundation, either version 3 of the
 *     License, or (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU Affero General Public License for more details.
 *
 *     You should have received a copy of the GNU Affero General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package it.cnr.anac.transparency.result;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.sun.net.httpserver.HttpServer;

import io.minio.MinioClient;
import io.minio.RemoveObjectArgs;
import io.minio.errors.ErrorResponseException;
import it.cnr.anac.transparency.result.services.MinioConfiguration;

/**
 * Verifica il numero di tentativi effettuati dal client Minio quando il server
 * risponde con uno stato ritentabile (503).
 */
class MinioConfigurationTest {

  private static final byte[] SLOW_DOWN = ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
      + "<Error><Code>SlowDown</Code><Message>Please reduce your request rate.</Message>"
      + "<RequestId>1</RequestId><HostId>1</HostId></Error>").getBytes(StandardCharsets.UTF_8);

  private HttpServer server;
  private final AtomicInteger requests = new AtomicInteger();

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", exchange -> {
      requests.incrementAndGet();
      exchange.getResponseHeaders().add("Content-Type", "application/xml");
      exchange.sendResponseHeaders(503, SLOW_DOWN.length);
      try (OutputStream body = exchange.getResponseBody()) {
        body.write(SLOW_DOWN);
      }
    });
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  private MinioClient minioClient(int retryMaxAttempts) {
    MinioConfiguration configuration = new MinioConfiguration();
    ReflectionTestUtils.setField(configuration, "url",
        "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort());
    ReflectionTestUtils.setField(configuration, "accessKey", "access");
    ReflectionTestUtils.setField(configuration, "accessSecret", "secret");
    ReflectionTestUtils.setField(configuration, "retryMaxAttempts", retryMaxAttempts);
    return configuration.minioClient();
  }

  private void removeObject(MinioClient client) {
    // La region esplicita evita la richiesta di GetBucketLocation, che verrebbe contata.
    assertThrows(ErrorResponseException.class, () -> client.removeObject(
        RemoveObjectArgs.builder().bucket("bucket-test").region("us-east-1").object("obj").build()));
  }

  @Test
  void senzaConfigurazioneNessunRetry() {
    removeObject(minioClient(1));
    assertEquals(1, requests.get());
  }

  @Test
  void numeroDiTentativiConfigurabile() {
    removeObject(minioClient(3));
    assertEquals(3, requests.get());
  }
}
