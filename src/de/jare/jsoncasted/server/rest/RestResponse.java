/*
 * MIT License
 *
 * Copyright (c) 2026 Janusch Rentenatus
 */
package de.jare.jsoncasted.server.rest;

/**
 * One REST reply: HTTP status plus a JSON body (always application/json, errors included).
 */
public record RestResponse(int status, String body) {

    public static RestResponse ok(Object jsonValue) {
        return new RestResponse(200, RestJson.write(jsonValue));
    }

    public static RestResponse created(Object jsonValue) {
        return new RestResponse(201, RestJson.write(jsonValue));
    }
}
