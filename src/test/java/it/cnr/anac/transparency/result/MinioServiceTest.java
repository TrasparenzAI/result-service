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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import com.sun.net.httpserver.HttpServer;

import io.minio.MinioAsyncClient;
import io.minio.RemoveObjectArgs;
import it.cnr.anac.transparency.result.models.StorageData;
import it.cnr.anac.transparency.result.services.MinioService;
import okhttp3.OkHttpClient;

class MinioServiceTest {

  private static StorageData storageData(String objectId, String screenshotId) {
    StorageData storageData = new StorageData();
    storageData.setObjectBucket("sources");
    storageData.setObjectId(objectId);
    storageData.setScreenshotBucket("screenshots");
    storageData.setScreenshotId(screenshotId);
    return storageData;
  }

  @Test
  void minioNonRaggiungibileNonPropagaEccezioni() {
    // Simula una connessione rifiutata senza aprire socket: l'SDK minio la riceve
    // come farebbe con un errore di rete reale e la propaga a modo suo.
    OkHttpClient unreachable = new OkHttpClient.Builder()
        .addInterceptor(chain -> {
          throw new ConnectException("Connection refused");
        })
        .build();
    MinioAsyncClient minioClient = MinioAsyncClient.builder()
        .endpoint("http://minio.invalid:9000")
        .httpClient(unreachable)
        .credentials("access", "secret")
        .region("us-east-1")
        .build();
    MinioService service = new MinioService(minioClient);

    assertEquals(0, service.deleteStorageData(storageData("source-1", "screenshot-1")));
  }

  @Test
  void rimozioneMassivaProsegueDopoUnErroreDiRete() throws Exception {
    MinioAsyncClient minioClient = mock(MinioAsyncClient.class);
    when(minioClient.removeObject(any(RemoveObjectArgs.class)))
        .thenReturn(CompletableFuture.failedFuture(new ConnectException("Connection refused")))
        .thenReturn(CompletableFuture.completedFuture(null));
    MinioService service = new MinioService(minioClient);

    int deleted = service.removeObjects(List.of(
        storageData("source-1", "screenshot-1"),
        storageData("source-2", "screenshot-2"))).get();

    verify(minioClient, times(4)).removeObject(any(RemoveObjectArgs.class));
    assertEquals(3, deleted);
  }

  /**
   * Minio che accetta la connessione ma non risponde finché non viene fermato: senza
   * un'attesa interrompibile ogni richiesta resterebbe bloccata fino al timeout di I/O
   * dell'SDK (5 minuti).
   */
  private static final class MinioBloccato implements AutoCloseable {
    // Indirizzo IPv4 esplicito: l'URL del Minio è costruito senza parentesi per IPv6.
    private static final String LOOPBACK = "127.0.0.1";
    final CountDownLatch richiestaRicevuta = new CountDownLatch(1);
    final AtomicInteger richieste = new AtomicInteger();
    private final CountDownLatch sblocca = new CountDownLatch(1);
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final HttpServer server;

    MinioBloccato() throws IOException {
      server = HttpServer.create(new InetSocketAddress(InetAddress.getByName(LOOPBACK), 0), 0);
      server.setExecutor(pool);
      server.createContext("/", exchange -> {
        richieste.incrementAndGet();
        richiestaRicevuta.countDown();
        try {
          sblocca.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
        exchange.sendResponseHeaders(204, -1);
        exchange.close();
      });
      server.start();
    }

    MinioAsyncClient client() {
      return MinioAsyncClient.builder()
          .endpoint("http://" + LOOPBACK + ":" + server.getAddress().getPort())
          .credentials("access", "secret")
          .region("us-east-1")
          .build();
    }

    @Override
    public void close() {
      sblocca.countDown();
      server.stop(0);
      pool.shutdownNow();
    }
  }

  private static List<StorageData> treElementi() {
    return List.of(
        storageData("source-1", "screenshot-1"),
        storageData("source-2", "screenshot-2"),
        storageData("source-3", "screenshot-3"));
  }

  @Test
  void interruzioneDuranteLaRimozioneMassivaConMinioBloccato() throws Exception {
    ExecutorService worker = Executors.newSingleThreadExecutor();
    try (MinioBloccato minio = new MinioBloccato(); MinioAsyncClient minioClient = minio.client()) {
      MinioService service = new MinioService(minioClient);
      Future<Integer> cancellazione = worker.submit(() -> service.removeObjects(treElementi()).get());

      assertTrue(minio.richiestaRicevuta.await(10, TimeUnit.SECONDS), "il Minio non ha ricevuto richieste");
      long inizio = System.nanoTime();
      worker.shutdownNow();

      assertEquals(0, cancellazione.get(5, TimeUnit.SECONDS));
      assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - inizio) < 5);
      assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
      // dopo l'interruzione non partono altre rimozioni
      assertEquals(1, minio.richieste.get());
    } finally {
      worker.shutdownNow();
    }
  }

  @Configuration
  @EnableAsync
  static class ContestoAsync {
    static MinioAsyncClient minioClient;

    @Bean
    ThreadPoolTaskExecutor taskExecutor() {
      ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
      executor.setThreadNamePrefix("task-");
      return executor;
    }

    @Bean
    MinioService minioService() {
      return new MinioService(minioClient);
    }
  }

  @Test
  void chiusuraDelContestoInterrompeLaRimozioneAsincrona() throws Exception {
    // Come allo spegnimento del servizio: l'executor dei metodi @Async attenderebbe la
    // fine dei task in corso, quindi deve essere il servizio a interromperli.
    try (MinioBloccato minio = new MinioBloccato(); MinioAsyncClient minioClient = minio.client()) {
      ContestoAsync.minioClient = minioClient;
      AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(ContestoAsync.class);
      CompletableFuture<Integer> cancellazione;
      try {
        cancellazione = context.getBean(MinioService.class).removeObjects(treElementi());
        assertTrue(minio.richiestaRicevuta.await(10, TimeUnit.SECONDS), "il Minio non ha ricevuto richieste");
      } finally {
        long inizio = System.nanoTime();
        context.close();
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - inizio) < 5,
            "la chiusura del contesto ha atteso la cancellazione bloccata");
      }
      assertEquals(0, cancellazione.get(5, TimeUnit.SECONDS));
      assertEquals(1, minio.richieste.get());
    } finally {
      ContestoAsync.minioClient = null;
    }
  }

  @Test
  void interruzionePrimaDelloScreenshotLoSalta() {
    MinioAsyncClient minioClient = mock(MinioAsyncClient.class);
    when(minioClient.removeObject(any(RemoveObjectArgs.class))).thenAnswer(invocation -> {
      Thread.currentThread().interrupt();
      return new CompletableFuture<Void>();
    });
    MinioService service = new MinioService(minioClient);

    try {
      assertEquals(0, service.deleteStorageData(storageData("source-1", "screenshot-1")));
      verify(minioClient, times(1)).removeObject(any(RemoveObjectArgs.class));
      // il flag di interruzione resta impostato per il chiamante
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
    assertFalse(Thread.currentThread().isInterrupted());
  }
}
