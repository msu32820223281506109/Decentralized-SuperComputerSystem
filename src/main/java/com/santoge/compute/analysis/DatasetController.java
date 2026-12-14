package com.santoge.compute.analysis;

import java.util.List;

import com.santoge.compute.analysis.AnalysisApi.DatasetResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping(AnalysisSecurity.API + "/datasets")
@Tag(name = "Analysis datasets")
@SecurityRequirement(name = AnalysisSecurity.BEARER_SCHEME)
@ApiResponse(responseCode = "401", description = "Owner token missing or expired")
@ApiResponse(responseCode = "429", description = "Request rate limit reached")
class DatasetController {

    private final TabularDatasets datasets;

    DatasetController(TabularDatasets datasets) {
        this.datasets = datasets;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Upload up to five tabular files totaling 100 MiB as one dataset",
            description = "Accepts CSV, TSV, XLS, XLSX, XLSM, and ODS. Imports the first worksheet from each workbook. Files must share column names.")
    @ApiResponse(responseCode = "201", description = "Dataset created", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Invalid data file or incompatible headers")
    @ApiResponse(responseCode = "413", description = "Dataset size limit exceeded")
    DatasetResponse upload(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                           @RequestPart("files") List<MultipartFile> files) {
        return datasets.upload(jwt.getSubject(), files);
    }

    @GetMapping
    @Operation(summary = "List recent datasets and their available columns")
    @ApiResponse(responseCode = "200", description = "Datasets owned by the signed-in user", useReturnTypeSchema = true)
    List<DatasetResponse> list(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                               @RequestParam(defaultValue = "20") @Min(1) @Max(50) int limit) {
        return datasets.list(jwt.getSubject(), limit);
    }
}
