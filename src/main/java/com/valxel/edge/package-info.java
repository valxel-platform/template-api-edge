/**
 * The product's public API edge: the one component partners' systems reach.
 *
 * <ul>
 *   <li>Each partner is a client of the product's Keycloak realm and calls with a token from the
 *       client-credentials grant, issued for the public API ({@link com.valxel.edge.EdgeSecurity}).
 *       No API keys to store: Keycloak holds the partner's secret, and the token lasts minutes.
 *   <li>Each route names the scope its calls need, the partner's plan sets its quota per minute and
 *       per day, counted in Redis across replicas ({@link com.valxel.edge.Admission}).
 *   <li>Calls go on to the services with the partner's token as it is: each service checks it again
 *       and applies its own permissions (VX-17).
 *   <li>Refusals are on the audit trail ({@link com.valxel.edge.EdgeAudit}); usage per partner,
 *       route and status goes to Kafka once a minute for billing ({@link com.valxel.edge.UsageMeter}).
 * </ul>
 */
package com.valxel.edge;
