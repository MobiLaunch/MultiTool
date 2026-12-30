                                            scope.launch(Dispatchers.IO) {
                                                try {
                                                    val descriptor = contentResolver.openFileDescriptor(sourceUri, "r")
                                                        ?: error("Could not open image for seekable inspection.")
                                                    val report = descriptor.use { parcel ->
                                                        FileInputStream(parcel.fileDescriptor).use { stream ->
                                                            DiskImageInspector.inspect(stream.channel, sourceSize)
                                                        }
                                                    }
                                                    runOnUiThread { imageInspection = report; inspectingImage = false }
                                                } catch (t: Throwable) {
                                                    runOnUiThread {
                                                        imageInspection = DiskImageInspector.Report("Unknown", false, "Inspection failed: " + (t.message ?: t.javaClass.simpleName), emptyList(), emptyList())
                                                        inspectingImage = false
                                                    }
                                                }
                                            }
                                        }
                                    }) { Text(if (inspectingImage) "Inspecting…" else "Inspect image") }
                                }
                                imageInspection?.let { report ->
                                    Text(report.summary, style = MaterialTheme.typography.bodyMedium,
                                        color = if (report.valid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
                                    report.partitions.forEach { partition ->
                                        Text("P" + partition.index + " · " + partition.type + " · " +
                                            (partition.name.ifBlank { "Unnamed" }) + " · LBA " + partition.firstLba + "–" + partition.lastLba,
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    report.warnings.forEach { warning ->
                                        Text("Warning: " + warning, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }

                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text(if (flexCatalog) "ChromeOS Flex recovery catalog" else "ChromeOS recovery catalog", style = MaterialTheme.typography.titleLarge)
                                Text(if (flexCatalog) "Browse Google's ChromeOS Flex installer images. Downloads are checked against the published size and SHA-1 before use." else "Browse official Chromebook recovery images by model, board, or manufacturer. Downloads are checked against Google's published size and SHA-1 before use.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(enabled = !catalogLoading && !downloadingRecovery, onClick = { flexCatalog = false; recoveryImages = emptyList(); recoveryStatus = "Chromebook recovery catalog selected." }) { Text("ChromeOS") }