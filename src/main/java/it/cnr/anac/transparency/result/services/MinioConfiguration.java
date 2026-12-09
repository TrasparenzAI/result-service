/*
 * Copyright (C) 2025 Consiglio Nazionale delle Ricerche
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
package it.cnr.anac.transparency.result.services;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.minio.Http;
import io.minio.BaseS3Client;
import io.minio.MinioAsyncClient;

@Configuration
public class MinioConfiguration {

  @Value("${minio.url}")
  private String url;
  
  @Value("${minio.access.key}")
  private String accessKey;
  
  @Value("${minio.access.secret}")
  private String accessSecret;

  /**
   * Numero massimo di tentativi per ogni richiesta al Minio che riceve una risposta
   * con stato "ritentabile" (es. 503). L'SDK minio 9 di default effettua 5 tentativi:
   * il valore predefinito 1 mantiene il comportamento della versione 8 (nessun retry),
   * per non allungare la cancellazione sincrona dei risultati e non aggiungere carico
   * su un Minio già in difficoltà.
   * Il limite riguarda i tentativi dell'SDK: OkHttp, indipendentemente, ripete una volta
   * una richiesta che riceve 503 con header "Retry-After: 0".
   */
  @Value("${minio.retry.max-attempts:1}")
  private int retryMaxAttempts;

  /**
   * Ritardo base (ms) del backoff esponenziale con jitter tra i tentativi: il tentativo
   * i-esimo attende un tempo casuale in [0, delay * 2^i). Usato solo con più di un tentativo;
   * con 0 i tentativi sono immediati.
   */
  @Value("${minio.retry.delay-ms:100}")
  private long retryDelayMs;

  /**
   * Client asincrono del Minio: permette di attendere le risposte in modo interrompibile
   * (vedi {@link MinioService}). Spring lo chiude allo spegnimento del contesto.
   */
  @Bean
  public MinioAsyncClient minioClient() {
      MinioAsyncClient minioClient = MinioAsyncClient.builder()
              .endpoint(url)
              .credentials(accessKey, accessSecret)
              .build();
      configureRetry(minioClient);
      return minioClient;
  }

  /**
   * Applica al client la politica di retry configurata (tentativi e backoff).
   */
  public void configureRetry(BaseS3Client minioClient) {
    minioClient.setRetry(Http.RETRIABLE_STATUS_CODES, Math.max(0, retryDelayMs),
        Math.max(1, retryMaxAttempts));
  }
}
