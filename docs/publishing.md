# Checking a release

1. Run **Release** on `main` after the release PR passes. The workflow signs
   and stages the Maven artifacts, then creates a GitHub release with SBOMs
   and the portable CLI ZIP.
2. In [Central Portal](https://central.sonatype.com/publishing/deployments),
   verify the version, group and four modules, then choose **Publish**.
   The build waits for validation and leaves publication to the operator.
3. After Central propagation, run [Published artifacts](https://github.com/jcputney/magika-java/actions/workflows/published.yml)
   with the version (without the `v` prefix). A daily run also checks the
   latest GitHub release. The check requires 0.6.0 or newer. It fetches
   each POM and JAR URL directly from Central on a fresh runner, then resolves
   the dependencies of a standalone consumer. It exercises the channel API,
   the Tika service provider and verification using the CLI.

If the check receives HTTP 404, confirm publication and allow time for
propagation. Rerun **Published artifacts** for the same version. Do not
dispatch **Release** again to check a deployment.

For registry changes, review the compatibility table on the pull request.
The [upstream checks](upstream.md) describe how to regenerate it and
compare a proposed model update to the Python oracle.
