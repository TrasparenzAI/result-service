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
import io.minio.MinioClient;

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
   */
  @Value("${minio.retry.max-attempts:1}")
  private int retryMaxAttempts;

  @Bean
  public MinioClient minioClient() {
      MinioClient minioClient = MinioClient.builder()
              .endpoint(url)
              .credentials(accessKey, accessSecret)
              .build();
      minioClient.setRetry(Http.RETRIABLE_STATUS_CODES, null, Math.max(1, retryMaxAttempts));
      return minioClient;
  }
}
