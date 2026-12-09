/**
 * Servizio per effettuare le operazioni con il minio.
 *
 * @author Cristian Lucchesi
 */
package it.cnr.anac.transparency.result.services;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import com.google.common.base.Strings;

import io.minio.MinioAsyncClient;
import io.minio.RemoveObjectArgs;
import it.cnr.anac.transparency.result.models.StorageData;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Servizi per la rimozione del codice sorgente e screenshot salvati
 * nel minio.
 *
 * <p>Le rimozioni usano il client asincrono dell'SDK con un'attesa interrompibile: con
 * l'SDK minio 9 il client sincrono attende con {@code join()} e non risponde
 * all'interruzione del thread, quindi allo spegnimento del servizio una cancellazione
 * massiva verso un Minio bloccato restava in attesa fino al timeout di I/O di ogni
 * richiesta.</p>
 *
 * @author Cristian Lucchesi
 */
@Slf4j
@RequiredArgsConstructor
@Service
public class MinioService {

  private final MinioAsyncClient minioClient;

  /**
   * Rimuove sorgenti e screenshot degli elementi indicati. La rimozione è best-effort: gli
   * errori del Minio vengono registrati e la cancellazione prosegue. Se il thread viene
   * interrotto (ad esempio allo spegnimento del servizio) la cancellazione si ferma e gli
   * oggetti non ancora rimossi restano sul Minio.
   *
   * @return il numero di oggetti rimossi
   */
  @Async
  public CompletableFuture<Integer> removeObjects(List<StorageData> storageDataList) {
    log.info("Objects to remove = {}", storageDataList.size());
    int deleted = 0;
    int processed = 0;
    for (StorageData storageData : storageDataList) {
      if (Thread.currentThread().isInterrupted()) {
        log.warn("Cancellazione dal Minio interrotta: elaborati {} elementi su {}, rimossi {} oggetti",
            processed, storageDataList.size(), deleted);
        break;
      }
      deleted += deleteStorageData(storageData);
      processed++;
    }
    return CompletableFuture.completedFuture(deleted);
  }

  /**
   * Rimuove sorgente e screenshot di un elemento.
   *
   * @return il numero di oggetti rimossi (0, 1 o 2)
   */
  public Integer deleteStorageData(StorageData storageData) {
    int deleted = 0;
    if (!Strings.isNullOrEmpty(storageData.getObjectBucket())
        && removeObject("source", storageData.getObjectBucket(), storageData.getObjectId())) {
      log.info("Eliminato sorgente html da storage esterno bucket = {}, id = {}",
          storageData.getObjectBucket(), storageData.getObjectId());
      deleted++;
    }

    if (!Thread.currentThread().isInterrupted()
        && !Strings.isNullOrEmpty(storageData.getScreenshotBucket())
        && removeObject("screenshot", storageData.getScreenshotBucket(), storageData.getScreenshotId())) {
      log.info("Eliminata screenshot da storage esterno bucket = {}, id = {}",
          storageData.getScreenshotBucket(), storageData.getScreenshotId());
      deleted++;
    }
    return deleted;
  }

  /**
   * Rimuove un oggetto dal Minio attendendo la risposta in modo interrompibile.
   *
   * @return true se l'oggetto è stato rimosso
   */
  private boolean removeObject(String type, String bucket, String id) {
    log.debug("Removing {} bucket = {}, id = {}", type, bucket, id);
    CompletableFuture<Void> removal = null;
    try {
      removal = minioClient.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(id).build());
      removal.get();
      return true;
    } catch (InterruptedException e) {
      // Non è un errore del Minio: si ripristina il flag perché il chiamante interrompa
      // la cancellazione invece di proseguire con l'elemento successivo.
      Thread.currentThread().interrupt();
      removal.cancel(true);
      log.warn("Interrupted while removing {} bucket = {}, id = {}", type, bucket, id);
      return false;
    } catch (ExecutionException | RuntimeException e) {
      // La rimozione dal Minio è best-effort: errori del server e di rete non devono
      // interrompere la cancellazione.
      log.error("Unable to remove {} bucket = {}, id = {}", type, bucket, id,
          e instanceof ExecutionException ? e.getCause() : e);
      return false;
    }
  }

}
