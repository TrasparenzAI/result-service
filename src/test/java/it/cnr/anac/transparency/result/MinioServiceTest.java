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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.net.ConnectException;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.minio.MinioClient;
import io.minio.RemoveObjectArgs;
import it.cnr.anac.transparency.result.models.StorageData;
import it.cnr.anac.transparency.result.services.MinioService;
import okhttp3.OkHttpClient;

/**
 * La rimozione degli oggetti dal Minio è best-effort: gli errori vanno registrati
 * senza propagarsi ai chiamanti (cancellazione dei risultati in ResultController).
 */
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
    MinioClient minioClient = MinioClient.builder()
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
    MinioClient minioClient = mock(MinioClient.class);
    doThrow(new IllegalStateException(new ConnectException("Connection refused")))
        .doNothing()
        .when(minioClient).removeObject(any(RemoveObjectArgs.class));
    MinioService service = new MinioService(minioClient);

    int deleted = service.removeObjects(List.of(
        storageData("source-1", "screenshot-1"),
        storageData("source-2", "screenshot-2"))).get();

    verify(minioClient, times(4)).removeObject(any(RemoveObjectArgs.class));
    assertEquals(3, deleted);
  }
}
