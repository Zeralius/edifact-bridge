package io.github.zeralius.edibridge.service;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

/**
 * Settings under {@code edibridge.*}.
 *
 * @param maxInterchangeSize the largest interchange the API accepts; larger ones get 413. A
 *     despatch advice for a full truck is a few hundred kilobytes at most.
 */
@ConfigurationProperties("edibridge")
public record BridgeProperties(@DefaultValue("2MB") DataSize maxInterchangeSize) {}
