"""Failing K2 ART tests."""

load(":ij-debugger-tests.bzl", "include_k2")

# List of all failing tests excluding InlineScopesAndK2IdeK2CodeEvaluateExpressionTestGenerated and
# K2IndyLambdaKotlinSteppingTestGenerated which are just duplicates of
# K2IdeK2CodeKotlinEvaluateExpressionTestGenerated and K2IdeK2CodeKotlinSteppingTestGenerated.
_tests = [
    # b/578038532 (39 tests)
    "K2IdeK2CodeBreakpointHighlightingTestGenerated.testDefaultLambdaParameter",
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Lambdas.testLambdaOnSecondLine",
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Lambdas.testOneLineFunctionalExpression",
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Lambdas.testOneLineLambda",
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Lambdas.testTwoLambdasOnOneLineFirst",
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Uncategorized.testOnObjectHeader",
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Uncategorized.testSmartStepIntoLambdaWithParameterDestructuring",
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Uncategorized.testSmartStepIntoSamWithParameterDestructuring",
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Uncategorized.testStepIntoInlineLambdaWithParameterDestructuring2",
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Uncategorized.testStepIntoInlineSamWithParameterDestructuring",
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Uncategorized.testStepIntoSamWithParameterDestructuring",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testFunLiteral",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testFunctionCallStoredToVariable",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testInsideCallChain",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testLambdaWithImplicitReturn",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSeveralFunLiterals",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSeveralFunLiteralsInClass",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoAsyncLambda",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoDeferredLambdas",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoDeferredSamLambdas",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoJavaLambda",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoLabeledLambda",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoLambdaWithDefaultArgsFun",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoLambdaWithparametersDestructuring",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoLambdasOnManyLines",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoLambdasOnOneLine",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoMethodWithJvmNameAnnotation",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoOnLambdaBreakpoint",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoSamLambdaFromJavaFunInterface",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoSamLambdaFromKotlinFunInterface",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoStoredLambda",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoTargetsOrder",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoToLambdaParameter",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoToLambdaParameterAfterSam",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepWithInlineClass",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testStepOverInvokeMethodInLambda",
    "K2IdeK2CodeKotlinSteppingTestGenerated$StepIntoOnly.testSyntheticMethods",
    "K2IdeK2CodeKotlinSteppingTestGenerated$StepIntoOnly.testSyntheticMethodsSkip",
    "K2IdeK2CodeKotlinSteppingTestGenerated$StepOver$Coroutines.testSequenceNested2",

    # b/495501447 (6 tests)
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testInitBlocks",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testStepThroughDefaultArgsConstructor",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Filters.testStepIntoSpecificKotlinClasses",
    "K2IdeK2CodeKotlinSteppingTestGenerated$StepIntoOnly.testLocalDelegatedPropertyAndClinit",
    "K2IdeK2CodeKotlinSteppingTestGenerated$StepOut.testStepOutConstructorWithValueClassParam",
    "K2IdeK2CodeKotlinSteppingTestGenerated$StepOver$Uncategorized.testStepOverConstructorWithValueClassParam",

    # b/592681734 (3 tests)
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSequentialInlineFunctionCalls",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSyntheticProvider",
    "K2IdeK2CodeKotlinSteppingTestGenerated$StepOver$Uncategorized.testStopInNamelessFunInInlineCall",

    # b/578123886 (2 tests)
    "K2IdeK2CodeBreakpointHighlightingTestGenerated.testMultiLineLambda",
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testCoroutineUnitElimination",

    # b/581450939, b/578038532 (2 tests)
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Frame.testFrameObject",
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Uncategorized.testInlineWithAnonymousObject",

    # b/575539285, b/578038532 (1 test)
    "K2IdeK2CodeBreakpointHighlightingTestGenerated.testAnonymousFun",

    # b/579461799 (1 test) - Android stack trace is actually the right one
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$MultipleBreakpoints$Uncategorized.testInlineStackTraceWithTryFinally",

    # b/590199136 (1 test)
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testFinallyBlock",

    # b/592681734, b/578038532 (1 test)
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Uncategorized.testStepIntoLambdaWithParameterDestructuring",

    # b/594584753 (1 test)
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoMultiplyInlinedLambdas",

    # IDEA-396940 (1 test)
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testIdea362864",

    # IDEA-397010 (1 test)
    "K2IdeK2CodeKotlinSteppingTestGenerated$Custom.testSmartStepIntoSuspendLambda",

    # https://youtrack.jetbrains.com/issue/IDEA-396866 (1 test)
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Frame.testIdea352803",
]
ART_K2_FAILING = [include_k2(test) for test in _tests]

_tests_with_errors = [
    # b/508255631 (2 tests)
    "InlineScopesAndK2IdeK2CodeEvaluateExpressionTestGenerated$SingleBreakpoint$Frame.testEvaluatableGetters",
    "K2IdeK2CodeKotlinEvaluateExpressionTestGenerated$SingleBreakpoint$Frame.testEvaluatableGetters",
]
TESTS_WITH_ERRORS = [include_k2(test) for test in _tests_with_errors]
