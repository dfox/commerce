package io.dfox.commerce.service

/**
 * Something a service couldn't do, which it returns and reports to its [ServiceLog]. Each service's
 * errors are a sealed family, so that a route can match every one.
 */
interface ServiceError
